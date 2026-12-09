---
title: Make a mob look at the player
description: Turn a mob's head toward you as you walk around it, with a limit so it never twists its neck too far.
sidebar_position: 2
kind: task
---

# Make a mob look at the player

![A waving zombie whose head turns to follow the player walking around it](img/zombie-looks-at-player.webp)
<!-- remake: a dev client with examples/animation/look-at-the-player, one zombie, G pressed, walking a half circle round it; animated WebP, 640x360, at most 5 s, under 1 MB -->

A zombie waves, and its head follows you as you walk around it. Use it for anything that should notice the player: a
shopkeeper, a guard, a pet.

This builds on [Make zombies wave](first-steps.md): the same clip, the same listeners file and language file, and the
same **G** key.

## The whole thing

Playing a clip alone, as the first lesson did, can't change the pose while it plays. To turn the head as well, you
give the zombie an **animation graph**: a small recipe, saved as a file, that says what the body does each frame. This
one plays the wave, then turns the head toward a point.

You need two files besides the first lesson's: the graph, and a new `ZombieModClient` that replaces the lesson's.

<!-- example: examples/animation/look-at-the-player/src/main/resources/assets/zombiemod/anim_graphs/wave_and_look.yaml#whole -->
```yaml title="src/main/resources/assets/zombiemod/anim_graphs/wave_and_look.yaml"
_v: 1
variables:
  look_x: { type: float }
  look_y: { type: float }
  look_z: { type: float }
output: look
nodes:
  wave: { kind: sequence_player, clip: zombiemod:anims/wave, loop: true }
  look:
    kind: look_at
    source: wave
    bone: head
    target: { space: world, location: [look_x, look_y, look_z] }   # the variables, set each frame
    look_at_axis: [0, 0, -1]    # the way a vanilla mob's face looks: -z
    look_up_axis: [0, 1, 0]     # keeps the head level
    clamp: 70                   # never more than 70 degrees: no owl necks
```

<!-- example: examples/animation/look-at-the-player/src/main/java/com/example/zombiemod/client/ZombieModClient.java#whole -->
```java title="src/main/java/com/example/zombiemod/client/ZombieModClient.java"
package com.example.zombiemod.client;

import com.crystalgraphics.animation.CgAnimInstance;
import com.crystalgraphics.animation.graph.CgAnimGraph;
import com.crystalgraphics.animation.graph.CgAnimGraphDefinition;
import com.crystalgraphics.animation.graph.CgAnimVariable;
import com.crystalgraphics.api.mesh.CgMeshLoader;
import com.crystalgraphics.asset.kind.CgBodyKinds;
import com.crystalgraphics.asset.load.CgAssetRef;
import com.crystalgraphics.asset.load.CgVfxAssets;
import com.crystalgraphics.lifecycle.CgLifecycleListener;
import com.crystalgraphics.mc.model.CgVanillaHumanoid;
import com.crystalgraphics.mc.model.CgVanillaPoses;
import com.crystalgraphics.platform.input.CgKeyBindings;
import com.crystalgraphics.platform.input.CgKeyCodes;
import com.crystalgraphics.platform.world.CgEntityQuery;
import com.crystalgraphics.world.CgEntityQueries;

public final class ZombieModClient implements CgLifecycleListener {

    // the graph file's three variables: the point in the world the head turns to
    static final CgAnimVariable<Float> LOOK_X = CgAnimVariable.floating("look_x");
    static final CgAnimVariable<Float> LOOK_Y = CgAnimVariable.floating("look_y");
    static final CgAnimVariable<Float> LOOK_Z = CgAnimVariable.floating("look_z");

    // the file assets/zombiemod/anim_graphs/wave_and_look.yaml
    static final CgAssetRef<CgAnimGraphDefinition> WAVE_AND_LOOK =
            CgVfxAssets.ref(CgBodyKinds.ANIM_GRAPH, "zombiemod:wave_and_look");
    static final double[] PLAYER = new double[CgEntityQuery.POSE_LENGTH];
    static CgAnimGraph graph;

    @Override
    public void onPreInit() {
        CgKeyBindings.declare("zombiemod:wave", CgKeyCodes.KEY_G, "zombiemod:keys", ZombieModClient::wave);
    }

    static void wave() {
        if (graph == null) {
            // made once and shared by every zombie, for the bones of Minecraft's humanoid mobs;
            // the clip id zombiemod:anims/wave is the file anims/wave.glb
            graph = WAVE_AND_LOOK.get().graph(CgVanillaHumanoid.SKELETON,
                    clip -> CgMeshLoader.sequences(clip + ".glb").get(0));
        }

        // where you are standing: the game's facts about you, read into an array
        CgEntityQuery entities = CgEntityQueries.client();
        double[] me = new double[CgEntityQuery.POSE_LENGTH];
        if (!entities.pose(entities.localPlayer(), 1f, me)) return;
        double x = me[CgEntityQuery.X], y = me[CgEntityQuery.Y], z = me[CgEntityQuery.Z];

        entities.within(x - 16, y - 16, z - 16, x + 16, y + 16, z + 16, id -> {
            // ignoring case: before 1.11 a zombie is "minecraft:Zombie"
            if (!"minecraft:zombie".equalsIgnoreCase(entities.type(id))) return;
            if (CgVanillaPoses.posing(id)) {
                CgVanillaPoses.stop(id);
            } else {
                CgVanillaPoses.play(id).graph(graph).onUpdate(ZombieModClient::lookAtPlayer);
            }
        });
    }

    /** Every frame, before the zombie is posed: your eyes are where its head should point. */
    static void lookAtPlayer(CgAnimInstance zombie, float seconds) {   // seconds since the last frame: unused here
        CgEntityQuery entities = CgEntityQueries.client();
        if (!entities.pose(entities.localPlayer(), 1f, PLAYER)) return;
        zombie.set(LOOK_X, (float) PLAYER[CgEntityQuery.X])
                .set(LOOK_Y, (float) (PLAYER[CgEntityQuery.Y] + PLAYER[CgEntityQuery.EYE_HEIGHT]))
                .set(LOOK_Z, (float) PLAYER[CgEntityQuery.Z]);
    }
}
```

**You should see:** press **G** near a zombie, then walk in a circle around it. It waves, and its head turns to keep
looking at you, until you're behind it: there the head stops at its shoulder.

The same graph can be built in Java instead of the file. Add this class beside `ZombieModClient`:

<!-- example: examples/animation/look-at-the-player/src/main/java/com/example/zombiemod/client/WaveAndLook.java#whole -->
```java title="src/main/java/com/example/zombiemod/client/WaveAndLook.java"
package com.example.zombiemod.client;

import com.crystalgraphics.animation.graph.CgAnimGraph;
import com.crystalgraphics.animation.graph.CgSequencePlayerNode;
import com.crystalgraphics.animation.ik.CgIkTarget;
import com.crystalgraphics.animation.ik.CgLookAtNode;
import com.crystalgraphics.api.mesh.CgMeshLoader;
import com.crystalgraphics.mc.model.CgVanillaHumanoid;

import static com.example.zombiemod.client.ZombieModClient.LOOK_X;
import static com.example.zombiemod.client.ZombieModClient.LOOK_Y;
import static com.example.zombiemod.client.ZombieModClient.LOOK_Z;

/** wave_and_look.yaml, built in Java instead of loaded from the file. */
final class WaveAndLook {

    private WaveAndLook() {
    }

    static CgAnimGraph graph() {
        CgSequencePlayerNode wave = CgSequencePlayerNode.of(CgMeshLoader.sequences("zombiemod:anims/wave.glb").get(0)).loop();
        return CgAnimGraph.builder("zombiemod:wave_and_look", CgVanillaHumanoid.SKELETON)
                .variables(LOOK_X, LOOK_Y, LOOK_Z)
                .output(CgLookAtNode.of(wave, "head", CgIkTarget.world(LOOK_X, LOOK_Y, LOOK_Z))   // the variables, set each frame
                        .lookAtAxis(0f, 0f, -1f)     // the way a vanilla mob's face looks: -z
                        .lookUpAxis(0f, 1f, 0f)      // keeps the head level
                        .clamp(70f))                 // never more than 70 degrees: no owl necks
                .build();
    }
}
```

and in `wave()`, make the graph from it instead of the file:

<!-- example: untested, the one line that changes in ZombieModClient above -->
```java
if (graph == null) {
    graph = WaveAndLook.graph();     // built in Java, not loaded from wave_and_look.yaml
}
```

## How it works

**A bone is one part of a body that moves.** Minecraft's humanoid mobs (zombies, skeletons, players) have a `head`,
a `body`, two arms and two legs. `CgVanillaHumanoid.SKELETON` is that set of bones, which the graph is made for.

**The graph has two steps**, which it calls **nodes**. Each has a `kind`:

- `wave` is a `sequence_player`: it plays a clip, here looping. The clip id `zombiemod:anims/wave` is the file
  `assets/zombiemod/anims/wave.glb`, without the `.glb`.
- `look` is a `look_at`: it takes the pose the wave made (`source: wave`) and turns one bone of it, `head`, toward a
  point. The graph's `output` is the last step: what the zombie shows.

`_v: 1` at the top is the file format's version. Every file of the engine's starts with it.

**The point is three variables.** A **variable** is a value your code hands the graph while it runs: here the x, y
and z of a spot in the world (`space: world`). The graph declares them, and `lookAtPlayer` sets them every frame to
your eyes. It runs every frame because `onUpdate` was given it when the graph started playing.

**The graph file is found by its id.** `CgVfxAssets.ref(CgBodyKinds.ANIM_GRAPH, "zombiemod:wave_and_look")` names
the file `assets/zombiemod/anim_graphs/wave_and_look.yaml`: the kind gives the folder, the id the file.

**Which way is the face.** The look-at turns the head until one of the head's own directions points at you.
`look_at_axis` names that direction: on Minecraft's own mobs, the way the face looks is -z.

> [!WARNING]
> On a model of your own, the face usually looks along +z instead, the way Blender and Blockbench export it. If the
> head turns away from you, or looks over its shoulder, change the axis to `[0, 0, 1]`.

**The limit.** `clamp: 70` stops the head turning more than 70 degrees from where the wave left it. Walk behind the
zombie and its head stops at its shoulder rather than spinning round.

**One graph, many zombies.** The graph is made once and every zombie plays it. Each keeps its own variables, so each
looks from where it stands.

## Variations

### Turn slowly, and not as far

A head that snaps to you looks robotic. Ease it over a third of a second, and stop it at 45 degrees. In the file, these
lines go under `look:`, replacing its `clamp`:

<!-- example: untested, the lines a variation changes in the graph above -->
```yaml
    clamp: 45
    interpolation_time: 0.3
    interpolation: sinusoidal     # starts slowly, speeds up, then slows into place
```

The same in Java, replacing `.clamp(70f)`:

<!-- example: untested, the lines a variation changes in the graph above -->
```java
.clamp(45f)
.interpolation(0.3f, CgLookAtNode.Blend.SINUSOIDAL, 0f)   // 0: start a new turn whenever you move at all
```

## See also

- [Make zombies wave](first-steps.md): the clip, the key and the files this page builds on.
- [Animation graph nodes](reference/nodes.md#look_at): every key the look-at node takes.
- [IK and look-at](guides/ik-and-look-at.md): feet on stairs, hands that reach, and the other nodes that place bones.
