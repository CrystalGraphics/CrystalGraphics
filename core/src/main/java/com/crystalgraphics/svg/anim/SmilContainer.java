package com.crystalgraphics.svg.anim;

import java.util.Iterator;
import com.crystalgraphics.svg.SvgDocument;
import com.crystalgraphics.svg.SvgNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.annotation.Nullable;

/**
 * The clock a document's animations share: it steps every timed element through its intervals in time order, then lets
 * the animations of each property, lowest priority first, write the value that shows.
 *
 * <pre>{@code
 * document.advance(1f / 60f);               // a host's frame: the container is stepped for it
 * document.setCurrentTime(2.5f);            // a seek, forwards or back
 * document.dispatchEvent("button", "click") // begin="button.click" now begins
 * }</pre>
 *
 * <ul>
 *   <li>One container per {@link SvgDocument}, made with it; nothing here is called from outside the package.</li>
 *   <li>Going back in time starts every element again from 0 and runs forward to the new time, as a seek does.</li>
 *   <li>Several animations of one property on one element are a <i>sandwich</i>: the one that began last is on top, and
 *       {@code additive} and {@code accumulate} add to what is beneath.</li>
 * </ul>
 *
 * <p>Ported from Blink's {@code SMILTimeContainer} and {@code SMILAnimationSandwich} ({@code smil_time_container.cc},
 * {@code smil_animation_sandwich.cc}, Copyright Apple Inc., BSD-2-Clause).</p>
 */
public final class SmilContainer implements SmilTiming.Host {

    private static final int MAX_PASSES = 1000;

    private final SvgDocument document;
    private final List<SvgAnimation> animations = new ArrayList<>();
    private long now;
    private boolean changed;
    private final List<SvgAnimation> snapshot = new ArrayList<>();
    private boolean walking;

    /** What writes a property of an element now. */
    private static final class Writer {
        final SvgNode target;
        final SvgAnimatedProperty property;

        Writer(SvgNode target, SvgAnimatedProperty property) {
            this.target = target;
            this.property = property;
        }
    }

    private final Map<String, Writer> writers = new LinkedHashMap<>();

    /** The animations of one property of one element, kept until the tree or a target changes: frames allocate nothing. */
    private static final class Sandwich {
        final SvgNode target;
        final String key;
        final List<SvgAnimation> members = new ArrayList<>(1);
        final List<SvgAnimation> active = new ArrayList<>(1);

        Sandwich(SvgNode target, String key) {
            this.target = target;
            this.key = key;
        }
    }

    private final List<Sandwich> sandwiches = new ArrayList<>();
    /** The {@link SvgDocument#treeVersion} the sandwiches were made at; -1 to make them again. */
    private int grouped = -1;

    /** The container of {@code document}'s animations; a document makes its own. */
    public SmilContainer(SvgDocument document) {
        this.document = document;
    }

    // ── membership ──

    /** Walks the document for its animations, in order, and links their sync bases. Run when one is added or removed. */
    void relink() {
        List<SvgAnimation> found = new ArrayList<>();
        collect(document, found);
        for (SvgAnimation gone : animations) {
            if (!found.contains(gone)) gone.timing().disconnect();
        }
        for (SvgAnimation added : found) {
            if (!animations.contains(added)) added.timing().since(now);
        }
        animations.clear();
        animations.addAll(found);
        grouped = -1;
        int order = 0;
        for (SvgAnimation a : animations) a.timing().order(order++);
        for (SvgAnimation a : animations) a.timing().connect();
        // The new ones take their place in time, and the ones taken away stop writing
        run(now, false);
    }

    private static void collect(SvgNode from, List<SvgAnimation> into) {
        for (SvgNode child : from.children()) {
            if (child instanceof SvgAnimation a) into.add(a);
            collect(child, into);
        }
    }

    /** Has each animation say what it names that is not there. */
    public void checkNames() {
        for (SvgAnimation each : animations) each.checkNames();
    }

    boolean empty() {
        return animations.isEmpty();
    }

    // ── Host ──

    @Override
    @Nullable
    public SmilTiming timed(String id) {
        return document.find(id) instanceof SvgAnimation a ? a.timing() : null;
    }

    @Override
    public long latestUpdateTime() {
        return now;
    }

    @Override
    public void changed(SmilTiming timing) {
        changed = true;
    }

    @Override
    public void dispatch(SmilTiming timing, SmilTiming.Event event) {
        for (SvgAnimation a : animations) {
            if (a.timing() == timing) {
                a.fire(event);
                return;
            }
        }
    }

    // ── time ──

    /** Moves to {@code target} microseconds: forwards in steps, backwards by starting over. Every property then shows its value. */
    public void seek(long target) {
        run(target, true);
    }

    /** Moves forward to {@code target}, saying what repeats on the way. */
    public void advanceTo(long target) {
        run(Math.max(target, now), false);
    }

    /** The clock, in microseconds. */
    public long now() {
        return now;
    }

    /** An event happened to the element with this id: every condition that waits for it gets a time. */
    public void event(String id, String name) {
        for (SvgAnimation a : new ArrayList<>(animations)) {
            a.timing().eventHappened(id, name, now, a.targetIdentifier());
        }
        apply(now);
    }

    private void run(long target, boolean seek) {
        if (animations.isEmpty()) {
            now = target;
            apply(target);
            return;
        }
        if (target < now) {
            for (SvgAnimation a : animations) a.timing().reset(now, target);
            now = 0;
        }
        updateAt(now, seek);
        int guard = 0;
        while (guard++ < 1_000_000) {
            long next = SmilTime.UNRESOLVED;
            for (SvgAnimation a : animations) next = Math.min(next, a.timing().nextIntervalTime(now, !seek));
            if (next > target || next <= now) break;
            now = next;
            updateAt(now, seek);
        }
        now = target;
        updateAt(now, seek);
        apply(target);
    }

    /** Steps every element at {@code time} until none adds an instance time. */
    private void updateAt(long time, boolean seek) {
        for (int pass = 0; pass < MAX_PASSES; pass++) {
            changed = false;
            // A listener may add or take away animations, so a copy is walked; the same one each time unless it seeks
            List<SvgAnimation> walk = walking ? new ArrayList<>(animations.size()) : snapshot;
            walk.clear();
            for (int i = 0; i < animations.size(); i++) walk.add(animations.get(i));
            boolean outer = walking;
            walking = true;
            try {
                for (int i = 0; i < walk.size(); i++) {
                    SvgAnimation a = walk.get(i);
                    SmilTiming t = a.timing();
                    t.updateInterval(time);
                    List<SmilTiming.Event> events = t.updateActiveState(time, seek);
                    for (int e = 0; e < events.size(); e++) a.fire(events.get(e));
                }
            } finally {
                walking = outer;
            }
            if (!changed) break;
        }
    }

    // ── the sandwiches ──
    private void group() {
        Map<String, Sandwich> made = new LinkedHashMap<>();
        for (SvgAnimation a : animations) {
            SvgNode target = a.resolveTarget();
            String name = a.propertyName();
            if (target == null || name == null) continue;
            String key = System.identityHashCode(target) + ":" + name;
            made.computeIfAbsent(key, k -> new Sandwich(target, k)).members.add(a);
        }
        sandwiches.clear();
        sandwiches.addAll(made.values());
        grouped = document.treeVersion();
        // A writer whose animations are gone
        for (Iterator<Map.Entry<String, Writer>> it = writers.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Writer> each = it.next();
            if (made.containsKey(each.getKey())) continue;
            release(each.getValue());
            it.remove();
        }
    }

    private static void release(Writer writer) {
        writer.property.end(writer.target);
        writer.target.repaint();
    }

    /** Lets each property's animations write what shows at {@code time}, and gives back what no animation holds. */
    private void apply(long time) {
        if (grouped != document.treeVersion()) group();
        for (int s = 0; s < sandwiches.size(); s++) {
            Sandwich sandwich = sandwiches.get(s);
            List<SvgAnimation> members = sandwich.members, active = sandwich.active;
            // Lowest priority first; a handful at most, and already in order on all but the frame one begins
            for (int i = 1; i < members.size(); i++) {
                SvgAnimation next = members.get(i);
                int j = i - 1;
                while (j >= 0 && members.get(j).timing().higherPriorityThan(next.timing(), time)) {
                    members.set(j + 1, members.get(j));
                    j--;
                }
                members.set(j + 1, next);
            }
            active.clear();
            for (int i = 0; i < members.size(); i++) {
                SvgAnimation a = members.get(i);
                if (!a.timing().contributing(time)) continue;
                a.timing().updateProgress(time);
                active.add(a);
            }
            SvgNode target = sandwich.target;
            Writer writer = writers.get(sandwich.key);
            if (active.isEmpty()) {
                if (writer != null) release(writers.remove(sandwich.key));
                continue;
            }
            SvgAnimatedProperty property = active.get(active.size() - 1).property();
            if (property == null) continue;
            // Only from the last that overwrites what is beneath it
            int start = active.size();
            while (start > 0) {
                if (active.get(--start).overwritesUnderlying()) break;
            }
            Object value = property.base(target);
            boolean produced = false;
            for (int i = start; i < active.size(); i++) {
                Object next = active.get(i).valueOver(property, value, time);
                if (next != null) {
                    value = next;
                    produced = true;
                }
            }
            // An animation that is not valid gives nothing, and the cascade shows
            if (!produced) {
                if (writer != null) release(writers.remove(sandwich.key));
                continue;
            }
            if (writer == null) {
                property.start(target, value);
                writers.put(sandwich.key, new Writer(target, property));
            } else {
                property.tick(target, value);
            }
            target.repaint();
        }
    }
}
