package com.crystalgraphics.svg.anim;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.annotation.Nullable;

/**
 * The timing of one SMIL element: when it begins and ends, how often it repeats, and whether it is running at a time. The
 * model of SMIL Animation's timing chapter, as an element has it whatever it animates ({@code animate}, {@code set},
 * {@code animateTransform}, {@code animateMotion}).
 *
 * <pre>{@code
 * SmilTiming t = new SmilTiming(host);
 * t.begin("0s; other.end + 1s; click").dur("2s").repeatCount("3").fill(SmilTiming.Fill.FREEZE);
 * // a container steps every element's intervals, then asks each what it is doing:
 * t.updateInterval(now);
 * t.updateActiveState(now, false);
 * t.state();                 // INACTIVE, ACTIVE or FROZEN
 * t.progress();              // how far through one run of dur, 0 to 1
 * t.repeat();                // which run, from 0
 * }</pre>
 *
 * <ul>
 *   <li>{@code begin} and {@code end} are lists of <i>instance times</i>: offsets, {@code id.begin + 1s},
 *       {@code id.end}, {@code id.repeat(2)}, and events ({@code click}, {@code id.mouseover - 0.5s}). A time that is
 *       not known yet is added when its event happens, or its sync base's interval is known.</li>
 *   <li>An <i>interval</i> is a begin and an end resolved from those lists. {@code restart} says whether a later begin
 *       interrupts one that is running; {@code min}, {@code max}, {@code dur}, {@code repeatCount} and {@code repeatDur}
 *       decide how long it is active.</li>
 * </ul>
 *
 * <p>Easy to get wrong: a time container (not this class) drives {@link #updateInterval} and {@link #updateActiveState}
 * in time order; reading {@link #progress} before the active state is updated gives the last frame's.</p>
 *
 * <p>Ported from Blink's {@code SVGSMILElement} ({@code svg_smil_element.cc}, Copyright Apple Inc., BSD-2-Clause): the
 * interval resolution, restart, instance time lists and sync-base propagation are its, in its order of operations.</p>
 */
public final class SmilTiming {

    /** {@code restart}: when a begin may start it again. */
    public enum Restart { ALWAYS, WHEN_NOT_ACTIVE, NEVER }

    /** {@code fill}: what it shows after it ends. */
    public enum Fill { REMOVE, FREEZE }

    /** Where an element is in its life. */
    public enum State { INACTIVE, ACTIVE, FROZEN }

    /** What a timed element tells the world. */
    public enum Event { BEGIN, REPEAT, END }

    /** Where an instance time came from; a script's, an event's and a link's are kept apart from the rest on a rewind. */
    enum Origin { ATTRIBUTE, SCRIPT, SYNCBASE, REPEAT, EVENT, LINK }

    /** What a timed element needs of the container round it. */
    public interface Host {
        /** The timed element with this id, or null. */
        @Nullable
        SmilTiming timed(String id);

        /** The time the container last updated to: what a new instance time is measured from. */
        long latestUpdateTime();

        /** An instance time was added, so the container must step this element's next interval time again. */
        void changed(SmilTiming timing);

        /** {@code event} happened to this element. */
        void dispatch(SmilTiming timing, Event event);
    }

    /** One interval: where {@code begin} is {@link SmilTime#UNRESOLVED}, there is none. */
    public static final class Interval {
        static final Interval NONE = new Interval(SmilTime.UNRESOLVED, SmilTime.UNRESOLVED);
        /** When the interval ends. */
        public final long begin, end;

        Interval(long begin, long end) {
            this.begin = begin;
            this.end = end;
        }

        /** Whether the interval has a begin. */
        public boolean resolved() {
            return SmilTime.isFinite(begin);
        }

        boolean beginsAfter(long time) {
            return time < begin;
        }

        boolean endsAfter(long time) {
            return time < end;
        }

        boolean endsBefore(long time) {
            return !endsAfter(time);
        }

        boolean contains(long time) {
            return !beginsAfter(time) && endsAfter(time);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Interval i && i.begin == begin && i.end == end;
        }

        @Override
        public int hashCode() {
            return Long.hashCode(begin) * 31 + Long.hashCode(end);
        }
    }

    private static final class Instance {
        final long time;
        final Origin origin;

        Instance(long time, Origin origin) {
            this.time = time;
            this.origin = origin;
        }
    }

    /** A sorted list of instance times. */
    private static final class Times {
        final List<Instance> list = new ArrayList<>();

        void append(long time, Origin origin) {
            list.add(new Instance(time, origin));
        }

        void insertSortedAndUnique(long time, Origin origin) {
            int at = 0;
            while (at < list.size() && list.get(at).time < time) at++;
            for (int i = at; i < list.size() && list.get(i).time == time; i++) {
                if (list.get(i).origin == origin) return;
            }
            list.add(at, new Instance(time, origin));
        }

        void removeWithOriginExceptTime(Origin origin, long keep) {
            list.removeIf(i -> i.origin == origin && i.time != keep);
        }

        void removeBeforeWithOrigin(long before, Origin origin) {
            list.removeIf(i -> i.origin == origin && i.time < before);
        }

        /** Moves the written offsets by {@code by}. */
        void shift(long by) {
            for (int i = 0; i < list.size(); i++) {
                Instance at = list.get(i);
                if (at.origin == Origin.ATTRIBUTE && at.time != SmilTime.INDEFINITE) list.set(i, new Instance(at.time + by, at.origin));
            }
            sort();
        }

        void sort() {
            list.sort((a, b) -> Long.compare(a.time, b.time));
        }

        /** The first time strictly after {@code time}, or {@link SmilTime#UNRESOLVED}. */
        long nextAfter(long time) {
            for (Instance i : list) if (i.time > time) return i.time;
            return SmilTime.UNRESOLVED;
        }

        boolean isEmpty() {
            return list.isEmpty();
        }

        int size() {
            return list.size();
        }
    }

    private enum Kind { EVENT, SYNCBASE }

    /** One condition of a {@code begin} or {@code end} list that is not a plain offset. */
    private static final class Condition {
        final Kind kind;
        final boolean forBegin;
        final String baseId;
        final String name;
        final long offset;
        final int repeat;
        @Nullable
        SmilTiming base;

        Condition(Kind kind, boolean forBegin, String baseId, String name, long offset, int repeat) {
            this.kind = kind;
            this.forBegin = forBegin;
            this.baseId = baseId;
            this.name = name;
            this.offset = offset;
            this.repeat = repeat;
        }
    }

    private static final int MAX_INSTANCE_TIMES = 100;

    private final Host host;
    private final Times begins = new Times();
    private final Times ends = new Times();
    private final List<Condition> conditions = new ArrayList<>();
    private final Set<SmilTiming> dependents = new LinkedHashSet<>();
    private boolean hasEndEventConditions, hasEndAttributeSpecified;

    private long dur = SmilTime.UNRESOLVED, repeatDur = SmilTime.UNRESOLVED;
    private double repeatCount = Double.NaN;
    private long min, max = SmilTime.INDEFINITE;
    private Restart restart = Restart.ALWAYS;
    private Fill fill = Fill.REMOVE;

    private Interval interval = Interval.NONE, previous = Interval.NONE;
    private State state = State.INACTIVE;
    private boolean waitingForFirst = true, intervalChanged, instancesChanged, needsRevalidation, notifying;
    private float lastProgress;
    private int lastRepeat;
    private int order;
    /** When it joined a running document: what its offsets count from. */
    private long since;

    /** The timing of one element, asking {@code host} for the clock and the others. */
    public SmilTiming(Host host) {
        this.host = host;
        begins.append(0L, Origin.ATTRIBUTE);
    }

    // ── configuration ──

    /** {@code begin="..."}: a {@code ;} list of offsets, sync-base times and events. Absent means {@code 0s}. */
    public SmilTiming begin(@Nullable String list) {
        parseList(list, true);
        return this;
    }

    /** {@code end="..."}: the same forms; absent leaves the end to {@code dur} and {@code repeatCount}. */
    public SmilTiming end(@Nullable String list) {
        parseList(list, false);
        return this;
    }

    /** {@code dur}: a clock value, {@code indefinite}, or null for none. */
    public SmilTiming dur(@Nullable String clock) {
        long v = clock == null ? SmilTime.UNRESOLVED : SmilTime.parseClock(clock);
        dur = v <= 0 ? SmilTime.UNRESOLVED : v;
        return this;
    }

    /** {@code dur}: a clock value, {@code indefinite}, or null for none. */
    public SmilTiming dur(long micros) {
        dur = micros <= 0 ? SmilTime.UNRESOLVED : micros;
        return this;
    }

    /** {@code repeatDur}: how long its repeats may take together. */
    public SmilTiming repeatDur(@Nullable String clock) {
        long v = clock == null ? SmilTime.UNRESOLVED : SmilTime.parseClock(clock);
        repeatDur = v <= 0 ? SmilTime.UNRESOLVED : v;
        return this;
    }

    /** {@code repeatCount}: a number above 0, or {@code indefinite}; anything else is unspecified. */
    public SmilTiming repeatCount(@Nullable String value) {
        repeatCount = parseRepeatCount(value);
        return this;
    }

    /** {@code repeatCount}: a number of runs, {@code indefinite}, or null. */
    public SmilTiming repeatCount(double count) {
        repeatCount = count > 0 ? count : Double.NaN;
        return this;
    }

    private static double parseRepeatCount(@Nullable String value) {
        if (value == null) return Double.NaN;
        String t = value.trim();
        if (t.equals("indefinite")) return Double.POSITIVE_INFINITY;
        try {
            double d = Double.parseDouble(t);
            return d > 0 && !Double.isInfinite(d) && !Double.isNaN(d) ? d : Double.NaN;
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    /** {@code min}: the shortest its active time may be. */
    public SmilTiming min(@Nullable String clock) {
        long v = clock == null ? SmilTime.UNRESOLVED : SmilTime.parseClock(clock);
        min = v == SmilTime.UNRESOLVED || v < 0 ? 0 : v;
        return this;
    }

    /** {@code max}: the longest its active time may be. */
    public SmilTiming max(@Nullable String clock) {
        long v = clock == null ? SmilTime.UNRESOLVED : SmilTime.parseClock(clock);
        max = v == SmilTime.UNRESOLVED || v <= 0 ? SmilTime.INDEFINITE : v;
        return this;
    }

    /** {@code restart}: {@code always}, {@code whenNotActive} or {@code never}. */
    public SmilTiming restart(@Nullable String value) {
        restart = "never".equals(value) ? Restart.NEVER : "whenNotActive".equals(value) ? Restart.WHEN_NOT_ACTIVE : Restart.ALWAYS;
        return this;
    }

    /** {@code fill}: whether the last value stays. */
    public SmilTiming fill(Fill fill) {
        this.fill = fill;
        return this;
    }

    /** The position of the element in its document, which breaks a tie between two that began together. */
    public SmilTiming order(int documentOrder) {
        order = documentOrder;
        return this;
    }

    /**
     * Has the offsets of {@code begin} and {@code end} count from {@code now}, microseconds on the document's clock. In a
     * browser they count from the document's start, so one a script adds later is over before it shows.
     */
    void since(long now) {
        long by = now - since;
        since = now;
        if (by == 0L) return;
        begins.shift(by);
        ends.shift(by);
        instancesChanged = true;
    }

    // ── parsing the lists ──

    private void parseList(@Nullable String text, boolean forBegin) {
        Times list = forBegin ? begins : ends;
        conditions.removeIf(c -> c.forBegin == forBegin);
        if (!forBegin) {
            hasEndEventConditions = false;
            hasEndAttributeSpecified = false;
        }
        list.list.removeIf(i -> i.origin == Origin.ATTRIBUTE);
        if (text != null) {
            for (String item : text.split(";")) {
                if (item.isBlank()) continue;
                long value = SmilTime.parseClock(item);
                if (value == SmilTime.UNRESOLVED) {
                    parseCondition(item.trim(), forBegin);
                } else {
                    list.append(value == SmilTime.INDEFINITE ? value : value + since, Origin.ATTRIBUTE);
                    if (!forBegin) hasEndAttributeSpecified = true;
                }
            }
        } else if (forBegin) {
            // "If no attribute is present, the default begin value (an offset-value of 0) must be evaluated."
            list.append(since, Origin.ATTRIBUTE);
        }
        list.sort();
    }

    /** The ids {@code begin} and {@code end} name. */
    List<String> baseIds() {
        List<String> ids = new ArrayList<>();
        for (Condition c : conditions) if (!c.baseId.isEmpty()) ids.add(c.baseId);
        return ids;
    }

    private boolean parseCondition(String text, boolean forBegin) {
        int pos = text.indexOf('+');
        boolean negated = false;
        if (pos < 0) {
            pos = text.indexOf('-');
            negated = pos >= 0;
        }
        String condition;
        long offset = 0;
        if (pos < 0) {
            condition = text;
        } else {
            condition = text.substring(0, pos).trim();
            offset = SmilTime.parseOffset(text.substring(pos + 1));
            if (offset == SmilTime.UNRESOLVED) return false;
            if (negated) offset = -offset;
        }
        if (condition.isEmpty()) return false;
        // accesskey(...) is ignored, as in the other engines
        if (condition.toLowerCase(Locale.ROOT).startsWith("accesskey(") && condition.endsWith(")")) return false;
        int dot = unescapedDot(condition);
        String baseId = "";
        String name;
        if (dot < 0) {
            name = condition;
        } else {
            baseId = unescape(condition.substring(0, dot));
            name = condition.substring(dot + 1);
        }
        if (name.isEmpty()) return false;
        Kind kind;
        int repeat = -1;
        if (name.startsWith("repeat(") && name.endsWith(")")) {
            try {
                repeat = Integer.parseInt(name.substring(7, name.length() - 1).trim());
            } catch (NumberFormatException e) {
                return false;
            }
            if (repeat < 0) return false;
            name = "repeat";
            kind = Kind.SYNCBASE;
        } else if (name.equals("begin") || name.equals("end")) {
            if (baseId.isEmpty()) return false;
            kind = Kind.SYNCBASE;
        } else {
            kind = Kind.EVENT;
        }
        conditions.add(new Condition(kind, forBegin, baseId, name, offset, repeat));
        if (!forBegin) {
            hasEndAttributeSpecified = true;
            if (kind == Kind.EVENT || repeat != -1) hasEndEventConditions = true;
        }
        return true;
    }

    private static int unescapedDot(String s) {
        boolean escaped = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (escaped) escaped = false;
            else if (c == '\\') escaped = true;
            else if (c == '.') return i;
        }
        return -1;
    }

    private static String unescape(String s) {
        if (s.indexOf('\\') < 0) return s;
        StringBuilder out = new StringBuilder();
        boolean escaped = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (escaped || c != '\\') {
                out.append(c);
                escaped = false;
            } else {
                escaped = true;
            }
        }
        return out.toString();
    }

    // ── linking ──

    /**
     * Looks each sync-base condition's element up, and takes its times once it has an interval. Safe to call again.
     * The element may be this one: {@code begin="0s; me.end + 1s"} is how an animation restarts itself.
     */
    public void connect() {
        for (Condition c : conditions) {
            if (c.kind != Kind.SYNCBASE || c.base != null) continue;
            SmilTiming base = host.timed(c.baseId);
            if (base == null) continue;
            c.base = base;
            base.addDependent(this);
        }
    }

    /** Forgets every link: what leaving the tree does. */
    public void disconnect() {
        for (Condition c : conditions) {
            if (c.base != null) c.base.dependents.remove(this);
            c.base = null;
        }
    }

    private void addDependent(SmilTiming dependent) {
        dependents.add(dependent);
        if (interval.resolved()) dependent.fromSyncBase(this, interval.begin, interval.end, 0, Origin.SYNCBASE);
    }

    // ── an event or a call from outside ──

    /** {@code beginElement()} and {@code beginElementAt(offset)}: begins at the container's time plus {@code offset}. */
    public void beginAt(long micros) {
        addInstanceTimeAndUpdate(true, SmilTime.add(host.latestUpdateTime(), micros), Origin.SCRIPT);
    }

    /** {@code endElement()} and {@code endElementAt(offset)}. */
    public void endAt(long micros) {
        addInstanceTimeAndUpdate(false, SmilTime.add(host.latestUpdateTime(), micros), Origin.SCRIPT);
    }

    /** An event {@code name} happened to {@code targetId}: every matching condition gets an instance time. */
    boolean eventHappened(String id, String name, long time, @Nullable String ownTargetId) {
        boolean any = false;
        for (Condition c : new ArrayList<>(conditions)) {
            if (c.kind != Kind.EVENT || !c.name.equals(name)) continue;
            String base = c.baseId.isEmpty() ? ownTargetId : c.baseId;
            if (base == null || !base.equals(id)) continue;
            addInstanceTimeAndUpdate(c.forBegin, SmilTime.add(time, c.offset), Origin.EVENT);
            any = true;
        }
        return any;
    }

    private void addInstanceTimeAndUpdate(boolean forBegin, long time, Origin origin) {
        // A script cannot end what is not running
        if (!forBegin && state == State.INACTIVE && origin == Origin.SCRIPT) return;
        (forBegin ? begins : ends).insertSortedAndUnique(time, origin);
        instancesChanged = true;
        instanceListChanged();
    }

    private void fromSyncBase(SmilTiming base, long beginTime, long endTime, int repeatNr, Origin origin) {
        for (Condition c : conditions) {
            if (c.kind != Kind.SYNCBASE || c.base != base) continue;
            long time = SmilTime.UNRESOLVED;
            if (origin == Origin.SYNCBASE) {
                if (c.name.equals("begin")) time = SmilTime.add(beginTime, c.offset);
                else if (c.name.equals("end")) time = SmilTime.add(endTime, c.offset);
            } else {
                if (repeatNr != c.repeat) continue;
                time = SmilTime.add(beginTime, c.offset);
            }
            if (!SmilTime.isFinite(time)) continue;
            (c.forBegin ? begins : ends).insertSortedAndUnique(time, origin);
            instancesChanged = true;
        }
        if (!instancesChanged) return;
        // This element is being notified of its own change: let that update take the new times
        if (notifying) return;
        instanceListChanged();
    }

    /** {@code events} with one more; a frame with none makes no list. */
    private static List<Event> with(List<Event> events, Event event) {
        if (events.isEmpty()) events = new ArrayList<>(3);
        events.add(event);
        return events;
    }

    // ── durations ──

    private long simpleDuration() {
        return Math.min(dur, SmilTime.INDEFINITE);
    }

    private long repeatingDuration() {
        long simple = simpleDuration();
        if (simple == 0 || repeatDur == SmilTime.UNRESOLVED && Double.isNaN(repeatCount)) return simple;
        long rd = Math.min(repeatDur, SmilTime.INDEFINITE);
        long byCount = SmilTime.repeat(simple, repeatCount);
        if (byCount != SmilTime.UNRESOLVED) return Math.min(rd, byCount);
        return rd;
    }

    private long resolveActiveEnd(long resolvedBegin) {
        long resolvedEnd = SmilTime.INDEFINITE;
        if (!ends.isEmpty()) {
            long nextEnd = ends.nextAfter(resolvedBegin);
            if (nextEnd == SmilTime.UNRESOLVED) {
                // Open ended while an end event may still come, or no end was written
                boolean allowOpenEnded = hasEndEventConditions || !hasEndAttributeSpecified;
                if (!allowOpenEnded) return SmilTime.UNRESOLVED;
            } else {
                resolvedEnd = nextEnd;
            }
        }
        long preliminary;
        if (resolvedEnd != SmilTime.UNRESOLVED && dur == SmilTime.UNRESOLVED && repeatDur == SmilTime.UNRESOLVED
                && Double.isNaN(repeatCount)) {
            preliminary = SmilTime.sub(resolvedEnd, resolvedBegin);
        } else if (!SmilTime.isFinite(resolvedEnd)) {
            preliminary = repeatingDuration();
        } else {
            preliminary = Math.min(repeatingDuration(), SmilTime.sub(resolvedEnd, resolvedBegin));
        }
        long lo = min, hi = max;
        if (lo > hi) {
            // Both ignored, as the specification says
            lo = 0;
            hi = SmilTime.INDEFINITE;
        }
        return SmilTime.add(resolvedBegin, Math.min(hi, Math.max(lo, preliminary)));
    }

    private Interval resolveInterval(long beginAfter, long endAfter) {
        boolean first = waitingForFirst;
        int max = Math.max(begins.size() * 4, 1_000_000);
        int iterations = 0;
        for (int start = 0; start < begins.size(); start++) {
            int at = start;
            while (at < begins.size() && begins.list.get(at).time < beginAfter) at++;
            if (at >= begins.size() || begins.list.get(at).time == SmilTime.INDEFINITE) break;
            long beginTime = begins.list.get(at).time;
            long tempEnd = resolveActiveEnd(beginTime);
            if (tempEnd == SmilTime.UNRESOLVED) break;
            Interval found = new Interval(beginTime, tempEnd);
            // The interval must not end in the past
            if (tempEnd > endAfter) return found;
            // In the past, and the first resolved: it could be a frozen one that is showing
            if (first && tempEnd > 0) {
                interval = found;
                waitingForFirst = false;
            }
            start = at;
            beginAfter = tempEnd;
            if (iterations++ > max) break;
        }
        return Interval.NONE;
    }

    private void setNewInterval(Interval next) {
        interval = next;
        notifyDependentsOnNewInterval();
    }

    private void setNewIntervalEnd(long end) {
        interval = new Interval(interval.begin, end);
        notifyDependentsOnNewInterval();
    }

    private void notifyDependentsOnNewInterval() {
        notifyDependents(interval.begin, interval.end, 0, Origin.SYNCBASE);
    }

    private void notifyDependents(long beginTime, long endTime, int repeatNr, Origin origin) {
        // A dependent that adds a time must not bring this round again
        if (notifying) return;
        notifying = true;
        try {
            for (SmilTiming d : new ArrayList<>(dependents)) d.fromSyncBase(this, beginTime, endTime, repeatNr, origin);
        } finally {
            notifying = false;
        }
    }

    // ── stepping ──

    /** The next time something about this element changes: its interval begins or ends, it repeats, or a begin is due. */
    public long nextIntervalTime(long now, boolean includeRepeats) {
        long next = SmilTime.UNRESOLVED;
        if (interval.beginsAfter(now)) {
            next = interval.begin;
        } else if (interval.endsAfter(now)) {
            long simple = simpleDuration();
            if (includeRepeats && simple > 0) {
                long inInterval = SmilTime.sub(now, interval.begin);
                long untilRepeat = simple - Math.floorMod(inInterval, simple);
                long nextRepeat = SmilTime.add(now, untilRepeat);
                next = Math.min(nextRepeat, interval.end);
            } else {
                next = interval.end;
            }
        }
        long nextBegin = begins.nextAfter(now);
        if (SmilTime.isFinite(nextBegin)) next = Math.min(next, nextBegin);
        return next;
    }

    private void instanceListChanged() {
        long current = host.latestUpdateTime();
        boolean wasActive = state == State.ACTIVE;
        updateInterval(current);
        long before = SmilTime.sub(current, SmilTime.EPSILON);
        if (wasActive) state = determine(activeInterval(before), before);
        host.changed(this);
    }

    /** Re-resolves the interval at {@code now}: what the container does for each element whose time has come. */
    public void updateInterval(long now) {
        if (instancesChanged || needsRevalidation) {
            instancesChanged = false;
            needsRevalidation = false;
            discardOrRevalidate(now);
        }
        if (!handleRestart(now)) return;
        long beginAfter = lastIntervalEnd();
        Interval next = resolveInterval(beginAfter, now);
        if (next.equals(interval)) return;
        intervalChanged = true;
        if (interval.resolved()) previous = interval;
        // No more intervals: wait for an event to give an instance time
        if (!next.resolved()) {
            interval = next;
            return;
        }
        setNewInterval(next);
        prune(begins);
        prune(ends);
    }

    private void discardOrRevalidate(long now) {
        if (!interval.resolved()) return;
        // Not begun yet: drop it and resolve again
        if (interval.beginsAfter(now)) {
            interval = Interval.NONE;
            return;
        }
        // Not ended yet: resolve its end again
        if (interval.endsAfter(now)) {
            long end = resolveActiveEnd(interval.begin);
            if (end == SmilTime.UNRESOLVED) {
                interval = Interval.NONE;
                if (!previous.resolved()) waitingForFirst = true;
                return;
            }
            if (end != interval.end) setNewIntervalEnd(end);
        }
    }

    private boolean handleRestart(long now) {
        if (!waitingForFirst && restart == Restart.NEVER) return false;
        if (!interval.resolved() || interval.endsBefore(now)) return true;
        if (restart == Restart.ALWAYS) {
            long nextBegin = begins.nextAfter(interval.begin);
            if (interval.endsAfter(nextBegin)) {
                setNewIntervalEnd(nextBegin);
                return interval.endsBefore(now);
            }
        }
        return false;
    }

    private long lastIntervalEnd() {
        if (!waitingForFirst) {
            if (interval.resolved()) return interval.end;
            if (previous.resolved()) return previous.end;
        }
        return SmilTime.EARLIEST;
    }

    private void prune(Times times) {
        if (previous.resolved()) times.removeBeforeWithOrigin(previous.end, Origin.SCRIPT);
        if (times.size() > MAX_INSTANCE_TIMES) {
            int remove = times.size() - MAX_INSTANCE_TIMES;
            List<Instance> kept = new ArrayList<>();
            for (Instance i : times.list) {
                boolean keep = i.time == interval.begin || i.time == previous.begin || i.time == previous.end;
                if (remove > 0 && i.origin == Origin.SCRIPT && !keep) remove--;
                else kept.add(i);
            }
            times.list.clear();
            times.list.addAll(kept);
        }
    }

    // ── what it is doing ──

    private State determine(Interval of, long elapsed) {
        if (of.contains(elapsed)) return State.ACTIVE;
        if (waitingForFirst) return State.INACTIVE;
        return fill == Fill.FREEZE ? State.FROZEN : State.INACTIVE;
    }

    private Interval activeInterval(long elapsed) {
        if (!interval.resolved()) return previous;
        if (previous.resolved() && interval.beginsAfter(elapsed)) return previous;
        return interval;
    }

    /**
     * Moves to {@code now} and says what happened: {@code BEGIN}, {@code REPEAT} and {@code END} are for the host to tell
     * its listeners. A seek ({@code skipRepeat}) says nothing of repeats it jumps over.
     */
    public List<Event> updateActiveState(long now, boolean skipRepeat) {
        boolean wasActive = state == State.ACTIVE;
        state = determine(interval, now);
        boolean isActive = state == State.ACTIVE;
        boolean restarted = intervalChanged && previous.end == interval.begin;
        intervalChanged = false;
        List<Event> events = Collections.emptyList();
        if (wasActive && !isActive || restarted) events = with(events, Event.END);
        if (contributing(now)) {
            if (!wasActive && isActive || restarted) {
                events = with(events, Event.BEGIN);
                waitingForFirst = false;
            }
            if (!skipRepeat) {
                float progress = progressAt(now, true);
                int repeat = lastComputedRepeat;
                if (repeat != 0 && repeat != lastRepeat) {
                    notifyDependents(now, SmilTime.UNRESOLVED, repeat, Origin.REPEAT);
                    events = with(events, Event.REPEAT);
                }
                lastProgress = progress;
                lastRepeat = repeat;
            }
        }
        return events;
    }

    /** Whether it gives its animation a value at {@code elapsed}: running, or frozen, but not past its end with fill=remove. */
    public boolean contributing(long elapsed) {
        return state == State.ACTIVE && (fill == Fill.FREEZE || elapsed <= SmilTime.add(interval.begin, repeatingDuration()))
                || state == State.FROZEN;
    }

    private int lastComputedRepeat;

    /** Takes the progress and run at {@code now} as the current ones: what the container does before it reads them. */
    public void updateProgress(long now) {
        lastProgress = progressAt(now, true);
        lastRepeat = lastComputedRepeat;
    }

    private float progressAt(long now, boolean remember) {
        long simple = simpleDuration();
        lastComputedRepeat = 0;
        if (simple == SmilTime.INDEFINITE) return 0f;
        if (simple == 0) return 1f;
        Interval active = activeInterval(now);
        if (!active.resolved()) return 0f;
        long activeTime = SmilTime.sub(now, active.begin);
        long repeating = repeatingDuration();
        long repeat;
        long simpleTime;
        if (now >= active.end || activeTime > repeating) {
            long last = now >= active.end ? SmilTime.sub(active.end, active.begin) : repeating;
            if (!SmilTime.isFinite(last)) return 0f;
            repeat = last / simple;
            simpleTime = last % simple;
            if (simpleTime != 0) {
                simpleTime -= SmilTime.EPSILON;
            } else {
                simpleTime = simple;
                repeat--;
            }
        } else {
            repeat = activeTime / simple;
            simpleTime = activeTime % simple;
        }
        lastComputedRepeat = (int) Math.max(0, Math.min(Integer.MAX_VALUE, repeat));
        return (float) ((double) simpleTime / (double) simple);
    }

    /** How far through one run of {@code dur} it was at the last update, 0 to 1. */
    public float progress() {
        return lastProgress;
    }

    /** Which run, from 0, it was at the last update. */
    public int repeat() {
        return lastRepeat;
    }

    /** Whether it is waiting, running or done. */
    public State state() {
        return state;
    }

    /** The interval it is in or will be next. */
    public Interval interval() {
        return interval;
    }

    /** The interval a frozen or running animation is showing at {@code now}. */
    public Interval activeIntervalAt(long now) {
        return activeInterval(now);
    }

    /** One run's length in microseconds. */
    public long simpleDurationTime() {
        return simpleDuration();
    }

    /** {@code fill}: whether the last value stays. */
    public Fill fill() {
        return fill;
    }

    /** Whether a value written earlier than this one wins: the one that began later is on top. */
    public boolean higherPriorityThan(SmilTiming other, long now) {
        long mine = beginForPriority(now), theirs = other.beginForPriority(now);
        if (mine == theirs) return order > other.order;
        return mine > theirs;
    }

    private long beginForPriority(long now) {
        if (state == State.FROZEN && interval.beginsAfter(now)) return previous.begin;
        return interval.begin;
    }

    /** What a seek to {@code target} from {@code from} reports: the ends and begins the jump makes. */
    public List<Event> seekEvents(Interval starting) {
        List<Event> out = new ArrayList<>(2);
        if (state != State.ACTIVE) {
            if (starting.resolved()) out.add(Event.END);
            return out;
        }
        if (starting.resolved()) {
            if (interval.equals(starting)) return out;
            out.add(Event.END);
        }
        out.add(Event.BEGIN);
        return out;
    }

    /** Starts over: what rewinding the timeline does to an element. */
    public void reset(long now, long rewindTarget) {
        Interval current = activeInterval(now);
        long keep = current.begin <= rewindTarget ? current.begin : SmilTime.UNRESOLVED;
        for (Origin origin : new Origin[] {Origin.SCRIPT, Origin.EVENT, Origin.REPEAT, Origin.LINK}) {
            begins.removeWithOriginExceptTime(origin, keep);
            ends.removeWithOriginExceptTime(origin, SmilTime.UNRESOLVED);
        }
        state = State.INACTIVE;
        waitingForFirst = true;
        interval = Interval.NONE;
        previous = Interval.NONE;
        lastProgress = 0f;
        lastRepeat = 0;
        lastComputedRepeat = 0;
    }

    /** Whether any event or sync-base list could still give it an instance time. */
    public boolean listensToEvents() {
        for (Condition c : conditions) if (c.kind == Kind.EVENT) return true;
        return false;
    }

    /** The events a condition names, for a host that listens: {@code [id].name}. */
    public List<String> eventNames() {
        List<String> out = new ArrayList<>();
        for (Condition c : conditions) if (c.kind == Kind.EVENT) out.add(c.name);
        return out;
    }
}
