package com.crystalgraphics.sequence;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import javax.annotation.Nullable;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.crystalgraphics.mc.render.world.CgSequenceEntity;
import com.crystalgraphics.media.audio.CgAudioEngine;
import com.crystalgraphics.frame.CgTickFunction;
import com.crystalgraphics.frame.CgTickGroup;
import com.crystalgraphics.frame.CgWorld;
import com.crystalgraphics.frame.CgWorldSubsystem;
import com.crystalgraphics.util.trace.CgChannels;
import com.crystalgraphics.trace.CgTrace;
import com.crystalgraphics.sequence.animation.CgSequenceAnimationEvaluator;
import com.crystalgraphics.sequence.definition.CgSequenceDefinition;
import com.crystalgraphics.sequence.event.CgSequenceEventEvaluator;
import com.crystalgraphics.sequence.event.CgSequenceEventListener;
import com.crystalgraphics.sequence.notify.CgNotifyEvaluator;
import com.crystalgraphics.sequence.spawn.CgSequenceLight;
import com.crystalgraphics.sequence.spawn.CgSequencePuppet;
import com.crystalgraphics.sequence.spawn.CgSequenceSpawner;
import com.crystalgraphics.sequence.sound.CgSequenceSoundEvaluator;
import com.crystalgraphics.sequence.sound.CgSequenceSubtitleEvaluator;
import com.crystalgraphics.sequence.spawn.CgSequenceSystemEvaluator;
import com.crystalgraphics.sequence.state.CgSequenceBlender;
import com.crystalgraphics.sequence.state.CgSequenceStateEvaluator;
import com.crystalgraphics.world.CgAttachment;

/**
 * A world's sequences: every playing {@link CgSequencePlayer} and one evaluator a track kind, run over all of them
 * at once in fixed phases each frame. Unreal's {@code UMovieSceneEntitySystemLinker} and its runner, one per world
 * rather than one per sequence.
 *
 * <pre>{@code
 * CgSequencer sequencer = world.add(new CgSequencer());        // its tick runs in CgTickGroup.SEQUENCES
 * CgSequencePlayer player = sequencer.play(definition, Map.of("caster", goku));
 *
 * sequencer.register(new MyKindEvaluator());                    // a kind of your own
 * sequencer.evaluate(dt);                                       // what its tick does; a test or a tool calls it
 * }</pre>
 *
 * <p>A world holds up to two, one a {@link Role}: its gameplay sequencer ({@link #of}) and its widget sequencer
 * ({@link #widgets}), UMG's, for interface animation that must not slow with hit-stop or stop at a pause.</p>
 *
 * <pre>{@code
 * CgSequencer gameplay = CgSequencer.of(CgWorld.client());
 * CgSequencer ui = CgSequencer.widgets(CgWorld.client());
 * }</pre>
 *
 * <ul>
 *   <li>Find one by {@link #of} or {@link #widgets}, never {@code world.subsystem(CgSequencer.class)}: that returns
 *       whichever was added first.</li>
 *   <li>Each frame, in order: <b>advance</b> each player's range; <b>import</b> where it crossed a segment, its
 *       entries changing; <b>evaluate</b> each kind's entries across every player, in the order the evaluators were
 *       registered (the built-in state kinds first).</li>
 *   <li>Then <b>blend</b>: what every section of every player wrote into one target slot combines by blend type
 *       and weight (ease times {@code weight}), as Unreal's blenders do, and is written once. A slot's value before
 *       any sequence animated it is kept, and put back when its last animator leaves, if one of them restores
 *       state.</li>
 *   <li>Then <b>events</b>: the frame's {@code event} keys crossed and spans begun or ended, heard by the listeners of
 *       their side ({@link #listen}), as Unreal runs its event tokens after evaluation.</li>
 *   <li>A player that is {@linkplain CgSequencePlayer#stop() stopped} leaves at the next evaluation; one that
 *       finished holds its last frame. One that throws is logged and killed; the others go on.</li>
 *   <li>Evaluating allocates nothing; {@link #play} and the first entry of each section bind, once.</li>
 *   <li>What a play shows on the viewer's own screen (its camera, its unbound post, its {@code global} and
 *       {@code environment} tracks) applies only where the viewer is {@linkplain CgSequencePlayer#involved()
 *       involved}: tell it who the viewer is with {@link #viewer}.</li>
 * </ul>
 */
public final class CgSequencer extends CgWorldSubsystem {

    /** Trace zones: the whole frame, its spawn and import phases, its tracks' evaluation, its spawned objects' updates. */
    /** The most passes a frame runs: montage sections shorter than a frame looping are cut there. */
    static final int MAX_PASSES = 8;
    private static final Logger LOGGER = LogManager.getLogger("CgSequencer");

    public static final String EVALUATE_ZONE = "sequence.evaluate", SPAWN_ZONE = "sequence.spawn", IMPORT_ZONE = "sequence.import",
            TRACKS_ZONE = "sequence.tracks", SPAWNED_ZONE = "sequence.spawned", ADVANCE_ZONE = "sequence.advance",
            STOPPED_ZONE = "sequence.stopped", END_PASS_ZONE = "sequence.endPass";

    /**
     * Which clock a sequencer plays on: Unreal's linker roles. A world's sequencer advances on the world's dilated
     * time and holds while the game is paused; a widget sequencer is UMG's, ticked from the UI's own frame
     * ({@code UUMGSequenceTickManager}, on Slate's pre-tick) and still running behind a pause menu.
     */
    public enum Role {
        /** Gameplay: moves, cues, cameras. Dilated, paused with the game. */
        WORLD,
        /**
         * Interface animation: a damage number's pop, a widget's fade. Runs behind a pause menu, and a character's
         * hitstop never reaches it. It follows the world's {@link CgWorld#timeDilation}, unlike UMG, so a dev slow-motion
         * or frame step slows the HUD with the rest; nothing in gameplay sets that dilation.
         */
        WIDGETS
    }

    private final Role role;
    private final List<CgSequencePlayer> players = new ArrayList<>();
    /** The plays telling their finish this frame: scratch for {@link #tellFinished}. */
    private final List<CgSequencePlayer> finishing = new ArrayList<>();
    private final List<CgSequenceEvaluator> evaluators = new ArrayList<>();
    /** Each evaluator's trace zone, {@code sequence.tracks/<kind>}, named at its first evaluation. */
    private int[] evaluatorZones = new int[0];
    private final CgSequenceBlender blender = new CgSequenceBlender();
    private final Map<String, CgSequenceSpawner> spawners = new HashMap<>();
    private final List<CgSequenceEventListener> rpg = new ArrayList<>(), ours = new ArrayList<>();
    private double heardAgo;
    private CgTickFunction tick;
    @Nullable
    private CgSequenceTarget environment;
    /** The viewer's significance tier, low (0) to ultra (3): what a notify's {@code filter} reads. */
    private int significance = 3;
    /** Whether a role's target is the viewer's own character; null while every play involves the viewer. */
    @Nullable
    private Predicate<? super CgSequenceTarget> viewer;

    /** A world's sequencer: {@link Role#WORLD}. */
    public CgSequencer() {
        this(Role.WORLD);
    }

    /**
     * A sequencer on {@code role}'s clock. A widget sequencer is a client's alone: adding one to a server's world
     * throws.
     */
    public CgSequencer(Role role) {
        this.role = role;
        for (String kind : CgSequenceStateEvaluator.KINDS) evaluators.add(new CgSequenceStateEvaluator(kind, blender));
        evaluators.add(new CgSequenceSystemEvaluator());
        evaluators.add(new CgSequenceSoundEvaluator(this));
        evaluators.add(new CgSequenceSubtitleEvaluator(this));
        evaluators.add(new CgSequenceAnimationEvaluator());
        evaluators.add(new CgNotifyEvaluator(this, blender));
        evaluators.add(new CgSequenceEventEvaluator(this));
        spawners.put("light", CgSequenceLight.SPAWNER);
        spawners.put("puppet", CgSequencePuppet.DEFAULT);
        spawners.put("entity", CgSequenceEntity.SPAWNER);
    }

    @Override
    protected void initialize() {
        if (role == Role.WIDGETS) {
            if (server()) throw new IllegalStateException("a widget sequencer draws: a server's world has none");
            // UMG's own linker, ticked from Slate's pre-tick on its delta (UMGSequenceTickManager.cpp:49-56, 126, 288):
            // on through a pause. Dilated, unlike UMG: see Role.WIDGETS.
            tick = world().schedule().add(CgTickGroup.SEQUENCES, "crystalgraphics:sequencer.widgets", this::advance).whilePaused(true);
            return;
        }
        // On a server, headless evaluation each game tick (AUTHORITY); on a client, each frame. On the world's dilated
        // time, as Unreal's players advance (MovieSceneSequencePlayer.cpp: DeltaSeconds already times the effective
        // time dilation).
        tick = server() ? world().schedule().add(CgTickGroup.AUTHORITY, "crystalgraphics:sequencer", this::advance).onServer(true)
                : world().schedule().add(CgTickGroup.SEQUENCES, "crystalgraphics:sequencer", this::advance);
    }

    /** What its tick runs: {@code dt} on its role's clock. */
    void advance(float dt) {
        evaluate(dt * world().timeDilation());
    }

    /** The clock it plays on. */
    public Role role() {
        return role;
    }

    /** {@code world}'s gameplay sequencer ({@link Role#WORLD}), or null before one is added. */
    @Nullable
    public static CgSequencer of(CgWorld world) {
        return world.subsystem(CgSequencer.class, s -> s.role == Role.WORLD);
    }

    /**
     * {@code world}'s widget sequencer ({@link Role#WIDGETS}), added on first ask: what interface animation plays on.
     * Client only.
     *
     * <pre>{@code
     * CgSequencePlayer pop = CgSequencer.widgets(CgWorld.client()).play(POP, Map.of("number", target));
     * pop.jumpTo(0);   // the next hit replays the same player: no allocation
     * }</pre>
     */
    public static CgSequencer widgets(CgWorld world) {
        synchronized (world) {
            CgSequencer s = world.subsystem(CgSequencer.class, q -> q.role == Role.WIDGETS);
            return s != null ? s : world.add(new CgSequencer(Role.WIDGETS));
        }
    }

    @Override
    protected void deinitialize() {
        if (tick != null) tick.close();
    }

    /**
     * Plays {@code definition} from its start, its roles bound by name. Every section whose target is known binds
     * now: a slot a target lacks throws here, naming both.
     */
    public CgSequencePlayer play(CgSequenceDefinition definition, Map<String, ? extends CgSequenceTarget> roles) {
        return play(definition, roles, null);
    }

    /**
     * {@link #play(CgSequenceDefinition, Map)} at {@code origin}: Unreal's level sequence actor with its transform
     * origin. A spawnable with no {@code at} and a locator with no parent stand under it each frame, their keyed
     * transforms relative to it; what is placed on a role or another binding is not moved by it. Its scale is ignored.
     *
     * <pre>{@code
     * CgAttachment hit = (point, turn) -> { point[0] = x; point[1] = y; point[2] = z; if (turn != null) turn.identity(); return true; };
     * sequencer.play(spark, Map.of(), hit);            // a one-shot at a hit point, no roles
     * sequencer.play(move, Map.of("caster", goku), goku.attachment(null));   // riding the caster
     * }</pre>
     */
    public CgSequencePlayer play(CgSequenceDefinition definition, Map<String, ? extends CgSequenceTarget> roles,
                                 @Nullable CgAttachment origin) {
        return play(definition, roles, origin, 1f);
    }

    /**
     * {@link #play(CgSequenceDefinition, Map, CgAttachment)} scaled by {@code scale}: every spawnable and locator
     * standing under {@code origin} is scaled by it, as under a scaled attach parent. A cue's per-play scale.
     *
     * <pre>{@code
     * sequencer.play(spark, Map.of(), hit, 2f);       // the spark, twice its size
     * }</pre>
     */
    public CgSequencePlayer play(CgSequenceDefinition definition, Map<String, ? extends CgSequenceTarget> roles,
                                 @Nullable CgAttachment origin, float scale) {
        return start(new CgSequencePlayer(this, definition, roles).origin(origin, scale));
    }

    /**
     * A clip's notify sequence, played on the clock its parent's animation section drives, skipping its own animation
     * tracks of {@code clip}: the section already plays that clip. Its parent's, under its parent's origin.
     */
    CgSequencePlayer playNotifies(CgSequenceDefinition definition, Map<String, ? extends CgSequenceTarget> roles, String clip,
                                  @Nullable CgAttachment origin) {
        return start(new CgSequencePlayer(this, definition, roles).drivenFor(clip).parentOrigin(origin));
    }

    /**
     * A clip's notify sequence driven by the library playing the clip outside any sequence: the caller hands it the
     * clip's time each frame ({@link CgSequencePlayer#drive}) and stops it when the clip stops, however it stops. Its
     * one role, {@code caster}, is {@code role}. Client side; {@code clip} is the clip's id.
     */
    public CgSequencePlayer playClip(CgSequenceDefinition notifies, CgSequenceTarget role, String clip) {
        return playNotifies(notifies, Map.of("caster", role), clip, null);
    }

    private CgSequencePlayer start(CgSequencePlayer player) {
        CgSequenceDefinition definition = player.definition();
        if (!server()) {
            // A driven player's spawnables were checked as its parent started.
            if (!player.driven()) check(definition);
            for (int i = 0; i < definition.spawnables().size(); i++) player.placement(i);
        }
        player.bindAll();
        players.add(player);
        return player;
    }

    /** Throws, naming it, for a spawnable of {@code definition} or a sequence it plays that no spawner here can make. */
    private void check(CgSequenceDefinition definition) {
        for (CgSequenceDefinition.Spawnable s : definition.spawnables()) {
            CgSequenceSpawner spawner = spawners.get(s.kind());
            if (spawner == null) {
                throw new IllegalArgumentException(definition.id() + ": spawnables." + s.id() + ": no spawner makes a " + s.kind() + " spawnable here");
            }
            spawner.check(definition, s);
        }
        for (CgSequenceDefinition.Child c : definition.children()) check(c.definition());
    }

    /** What {@code environment} bindings write: the host world's fog, ambient light and grade. Null until a host sets it. */
    @Nullable
    public CgSequenceTarget environment() {
        return environment;
    }

    public CgSequencer environment(@Nullable CgSequenceTarget environment) {
        this.environment = environment;
        return this;
    }

    /**
     * Who watches: {@code mine} tells whether a role's target is this viewer's own character. A play then involves the
     * viewer only when its caster or its target is, so a remote player's move never takes this viewer's camera, post
     * or shaders.
     *
     * <pre>{@code
     * sequencer.viewer(target -> target instanceof Fighter f && f.entityId() == localPlayerId);
     * sequencer.viewer(null);   // every play involves the viewer: one player, a preview, the harness
     * }</pre>
     *
     * <ul>
     *   <li>Unset, every play involves the viewer: right with one player, wrong for a client of many.</li>
     *   <li>A role of kind {@code character} never involves the viewer: a bystander the move is not about.</li>
     * </ul>
     */
    public CgSequencer viewer(@Nullable Predicate<? super CgSequenceTarget> mine) {
        this.viewer = mine;
        return this;
    }

    /** True if {@code target} is the viewer's own character, or no viewer is set. */
    boolean isViewer(@Nullable CgSequenceTarget target) {
        return viewer == null || target != null && viewer.test(target);
    }

    /** True with no viewer set: every play involves the viewer. */
    boolean everyoneViews() {
        return viewer == null;
    }

    /** Adds {@code evaluator} for its kind; a kind already evaluated throws. */
    /** Whether a {@code kind} track has an evaluator here: what an installer asks before it registers one. */
    public boolean evaluates(String kind) {
        return registered(kind) >= 0;
    }

    public void register(CgSequenceEvaluator evaluator) {
        if (registered(evaluator.kind()) >= 0) throw new IllegalStateException("the " + evaluator.kind() + " kind already has an evaluator");
        evaluators.add(evaluator);
    }

    /** Makes {@code kind}'s spawnables ({@code system}, {@code prefab}, {@code post}...); replaces one already set. */
    public CgSequencer spawner(String kind, CgSequenceSpawner spawner) {
        spawners.put(kind, spawner);
        return this;
    }

    /** {@code kind}'s spawner; throws, naming the kind, where none is set. */
    CgSequenceSpawner spawner(String kind) {
        CgSequenceSpawner s = spawners.get(kind);
        if (s == null) throw new IllegalStateException("no spawner makes a " + kind + " spawnable: CgSequencer.spawner(\"" + kind + "\", ...)");
        return s;
    }

    /**
     * Adds {@code listener} for every sequence's {@code event} tracks of {@code side}, from the next frame on.
     *
     * <pre>{@code
     * sequencer.listen(Side.OURS, (player, phase, event, args) -> captions.show(event));
     * }</pre>
     */
    public CgSequencer listen(CgSequenceEventListener.Side side, CgSequenceEventListener listener) {
        (side == CgSequenceEventListener.Side.RPG ? rpg : ours).add(listener);
        return this;
    }

    /** Removes {@code listener}, added for {@code side}. */
    public void unlisten(CgSequenceEventListener.Side side, CgSequenceEventListener listener) {
        (side == CgSequenceEventListener.Side.RPG ? rpg : ours).remove(listener);
    }

    /**
     * Hands an event to {@code side}'s listeners; {@code secondsAgo} is how long before the frame's end it
     * fell, which they read through {@link #heardSecondsAgo()}.
     */
    public void hear(CgSequenceEventListener.Side side, CgSequencePlayer player, CgSequenceEventListener.Phase phase, String event,
              @Nullable Object args, double secondsAgo) {
        List<CgSequenceEventListener> to = side == CgSequenceEventListener.Side.RPG ? rpg : ours;
        heardAgo = secondsAgo;
        for (int i = 0; i < to.size(); i++) to.get(i).heard(player, phase, event, args);
        heardAgo = 0;
    }

    /**
     * While a listener hears an event: how long before the frame's end the event fell, in the viewer's
     * seconds. A frame hears every event it crossed at once, at its end; a sound starts on its own time by this.
     *
     * <pre>{@code
     * sequencer.listen(Side.OURS, (player, phase, event, args) ->
     *         audio.play(click, CgSoundClass.SFX, 1f, 1f, false, audio.clock().now() - sequencer.heardSecondsAgo()));
     * }</pre>
     *
     * <ul>
     *   <li>0 for a span's begin or end, and for a key of a section an event started: they have no time on the play's
     *       timeline.</li>
     *   <li>0 outside {@code heard}.</li>
     * </ul>
     */
    public double heardSecondsAgo() {
        return heardAgo;
    }

    /** The viewer's significance tier, 0 (low) to 3 (ultra): a notify filtered above it does not fire. */
    public int significance() {
        return significance;
    }

    public CgSequencer significance(int tier) {
        this.significance = tier;
        return this;
    }

    /** Whether its world is a dedicated server's, where presentation (a notify's behaviour) never runs. */
    /** Its world's audio, what its sound tracks play through; null on a server or where the host has no output. */
    @Nullable
    public CgAudioEngine audio() {
        return world() == null || server() ? null : CgAudioEngine.active(world());
    }

    public boolean server() {
        return world() != null && world().server();
    }

    /** The players now playing, in the order they started. */
    public List<CgSequencePlayer> players() {
        return players;
    }

    /** One frame: every player advanced {@code dt} seconds, then each kind evaluated over all of them. */
    public void evaluate(float dt) {
        try (CgTrace.Zone frame = CgTrace.zone(CgChannels.WORLD, EVALUATE_ZONE)) {
            for (int i = players.size() - 1; i >= 0; i--) {
                if (!players.get(i).stopped()) continue;
                try (CgTrace.Zone stopped = CgTrace.zone(CgChannels.WORLD, STOPPED_ZONE)) {
                    for (CgSequenceEvaluator e : evaluators) e.stopped(players.get(i));
                    players.get(i).cleanUp();
                }
                players.remove(i);
            }
            // A pass a montage section's end hands play on in: its rest from the next section's start, as Unreal's
            // montage sub-steps, at most MAX_PASSES a frame.
            boolean more = true;
            for (int pass = 0; more && pass < MAX_PASSES; pass++) {
                more = false;
                // Unreal's phases: spawn, then instantiation (import), then evaluation.
                for (int i = 0; i < players.size(); i++) {
                    CgSequencePlayer p = players.get(i);
                    if (p.stopped()) continue;
                    try {
                        try (CgTrace.Zone advance = CgTrace.zone(CgChannels.WORLD, ADVANCE_ZONE)) {
                            if (pass == 0) p.advance(dt);
                            else if (p.resumes()) p.resume();
                            else continue;
                        }
                        try (CgTrace.Zone spawn = CgTrace.zone(CgChannels.WORLD, SPAWN_ZONE)) {
                            p.spawnPhase();
                        }
                        try (CgTrace.Zone imports = CgTrace.zone(CgChannels.WORLD, IMPORT_ZONE)) {
                            p.importEntries(this);
                        }
                    } catch (RuntimeException ex) {
                        fail(p, ex);
                    }
                }
                try (CgTrace.Zone tracks = CgTrace.zone(CgChannels.WORLD, TRACKS_ZONE)) {
                    for (int e = 0; e < evaluators.size(); e++) {
                        if (evaluatorZones.length <= e) evaluatorZones = Arrays.copyOf(evaluatorZones, evaluators.size());
                        if (evaluatorZones[e] == 0) evaluatorZones[e] = CgTrace.name(TRACKS_ZONE + "/" + evaluators.get(e).kind());
                        try (CgTrace.Zone kind = CgTrace.zone(CgChannels.WORLD, evaluatorZones[e])) {
                            for (int i = 0; i < players.size(); i++) {
                                CgSequencePlayer p = players.get(i);
                                if (p.stopped()) continue;
                                try {
                                    p.evaluate(this, e);
                                } catch (RuntimeException ex) {
                                    fail(p, ex);
                                }
                            }
                        }
                    }
                    blender.apply();
                    for (int e = 0; e < evaluators.size(); e++) evaluators.get(e).postEvaluation();
                }
                try (CgTrace.Zone end = CgTrace.zone(CgChannels.WORLD, END_PASS_ZONE)) {
                    for (int i = 0; i < players.size(); i++) {
                        players.get(i).endPass();
                        more |= players.get(i).resumes();
                    }
                }
            }
            try (CgTrace.Zone spawned = CgTrace.zone(CgChannels.WORLD, SPAWNED_ZONE)) {
                for (int i = 0; i < players.size(); i++) players.get(i).updateSpawned();
            }
            tellFinished();
        }
    }

    /**
     * Each play that reached its end this frame tells its {@code onFinished} listeners, once its last frame is applied:
     * UMG's {@code OnAnimationFinished} after its final flush. Gathered first, since a listener may start or stop plays.
     * Then a widget animation still at its end retires ({@link CgSequencePlayer#retiring()}), unless a listener played
     * it again.
     */
    private void tellFinished() {
        finishing.clear();
        for (int i = 0; i < players.size(); i++) if (players.get(i).takeFinish()) finishing.add(players.get(i));
        for (int f = 0; f < finishing.size(); f++) {
            CgSequencePlayer p = finishing.get(f);
            List<Runnable> listeners = p.finishedListeners();
            for (int i = 0; i < listeners.size(); i++) {
                try {
                    listeners.get(i).run();
                } catch (RuntimeException e) {
                    LOGGER.error("{}: a finished listener threw", p.definition().id(), e);
                }
            }
        }
        finishing.clear();
        for (int i = 0; i < players.size(); i++) if (players.get(i).retiring()) players.get(i).stop();
    }

    /**
     * Ends a play whose evaluation threw, every other play going on: one sequence a kind cannot play (a binding it lacks)
     * never takes the world's sequences with it. Logged once, as the play leaves; {@link CgSequencePlayer#failure()} keeps it.
     */
    private static void fail(CgSequencePlayer p, RuntimeException e) {
        LOGGER.error("{} failed and is stopped: {}", p.definition().id(), e.toString(), e);
        p.fail(e);
    }

    /** {@code kind}'s evaluator, or -1 for none: on a server, for any kind that is not {@link CgSequenceEvaluator#headless()}. */
    int evaluatorIndex(String kind) {
        int i = registered(kind);
        return i >= 0 && server() && !evaluators.get(i).headless() ? -1 : i;
    }

    private int registered(String kind) {
        for (int i = 0; i < evaluators.size(); i++) if (evaluators.get(i).kind().equals(kind)) return i;
        return -1;
    }

    CgSequenceEvaluator evaluator(int index) {
        return evaluators.get(index);
    }
}
