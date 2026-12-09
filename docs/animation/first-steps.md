---
title: Make zombies wave
description: Your first animation, in about 15 minutes. Press G and every zombie near you waves its arm, using Minecraft's own zombie model and one small clip.
sidebar_position: 1
kind: lesson
---

# Make zombies wave

![Three zombies in a field at night, each with its right arm raised over its head, waving](img/zombies-wave.webp)
<!-- remake: a dev client with examples/animation/first-steps, step 4's commands, G pressed; animated WebP, 640x360, at most 5 s, under 1 MB -->

By the end of this lesson, pressing **G** makes every zombie near you raise its arm and wave, while it carries on
wandering. Pressing **G** again puts their arms down. You write one Java class and add three small files. About 15
minutes.

## What you need

- A Forge, NeoForge or Fabric mod that you can start from your IDE with `runClient`: the **development client**.
- CrystalGraphics in that mod's build. If it isn't there yet, the section
  [One version](../SETUP.md#one-version) has the lines to add; you need nothing else from that page.
- Your mod's id. This page uses `zombiemod`: use yours everywhere you see `zombiemod`.

## 1. Add the wave clip

A **clip** is one recorded movement, like the pages of a flip book: where each part of the body is, moment by moment.
Clips are made in tools like Blender or Blockbench and saved as a file. This one is ready for you.

Download [wave.glb](https://github.com/CrystalGraphics/CrystalGraphics/raw/master/examples/animation/first-steps/src/main/resources/assets/zombiemod/anims/wave.glb)
and save it in your mod as:

```text
src/main/resources/assets/zombiemod/anims/wave.glb
```

It is 1.2 seconds long and loops: the right arm swings above the head while the head tilts in time.

**You should see:** `wave.glb` in your IDE's file tree, under `assets/zombiemod/anims/`.

**If you don't:** check every folder name is lowercase. Minecraft only finds lowercase paths.

## 2. Write the code

Make a new class, `ZombieModClient`, in a package called `client` inside your mod's package. Here it is whole:

<!-- example: examples/animation/first-steps/src/main/java/com/example/zombiemod/client/ZombieModClient.java#whole -->
```java title="src/main/java/com/example/zombiemod/client/ZombieModClient.java"
package com.example.zombiemod.client;

import com.crystalgraphics.api.animation.CgAnimSequence;
import com.crystalgraphics.api.mesh.CgMeshLoader;
import com.crystalgraphics.lifecycle.CgLifecycleListener;
import com.crystalgraphics.mc.model.CgVanillaPoses;
import com.crystalgraphics.platform.input.CgKeyBindings;
import com.crystalgraphics.platform.input.CgKeyCodes;
import com.crystalgraphics.platform.world.CgEntityQuery;
import com.crystalgraphics.world.CgEntityQueries;

public final class ZombieModClient implements CgLifecycleListener {

    @Override
    public void onPreInit() {
        // G runs wave(), and the player can change it in Controls
        CgKeyBindings.declare("zombiemod:wave", CgKeyCodes.KEY_G, "zombiemod:keys", ZombieModClient::wave);
    }

    static void wave() {
        CgAnimSequence wave = CgMeshLoader.sequences("zombiemod:anims/wave.glb").get(0);

        // where you are standing: the game's facts about you, read into an array
        CgEntityQuery entities = CgEntityQueries.client();
        double[] me = new double[CgEntityQuery.POSE_LENGTH];
        if (!entities.pose(entities.localPlayer(), 1f, me)) return;
        double x = me[CgEntityQuery.X], y = me[CgEntityQuery.Y], z = me[CgEntityQuery.Z];

        // every zombie within 16 blocks of you
        entities.within(x - 16, y - 16, z - 16, x + 16, y + 16, z + 16, id -> {
            // ignoring case: before 1.11 a zombie is "minecraft:Zombie"
            if (!"minecraft:zombie".equalsIgnoreCase(entities.type(id))) return;
            if (CgVanillaPoses.posing(id)) {
                CgVanillaPoses.stop(id);                 // already waving: back to its own walk
            } else {
                CgVanillaPoses.play(id).play(wave);      // waves, looping, until you press G again
            }
        });
    }
}
```

Change `com.example.zombiemod` to your mod's package. Each part, in order:

- **`onPreInit`** runs once, as the game starts. It declares the **G** key and says that pressing it runs `wave()`.
  The key shows in Controls under a name from your language file, in step 3.
- **`CgMeshLoader.sequences`** reads the clips out of `wave.glb`. The file holds one, so `get(0)` is the wave.
- **The three lines after "where you are standing"** ask the game where you are. `me` is an array the game fills with
  facts about you, and `me[CgEntityQuery.X]` is your x. The `1f` means "where you are right now".
- **`entities.within`** visits every entity in a box 32 blocks wide around you. The code keeps only the zombies.
- **`CgVanillaPoses.play(id)`** takes over that zombie's body. From now on the engine says where its arms, legs and head
  are, every frame, instead of Minecraft. **`.play(wave)`** gives it the clip to play, looping.
- **`CgVanillaPoses.stop(id)`** hands the body back to Minecraft, and the zombie moves as usual again.

You don't register this class in your main mod class. Step 3 does that.

> [!WARNING]
> Keep this class in its own `client` package, and never call it from code that also runs on a server. A dedicated
> server has no models and no keys. Step 3 makes sure only a player's game ever loads it.

**You should see:** the class compiles, with no red underlines.

**If you don't:** an import is red. Check CrystalGraphics is in your build ([One version](../SETUP.md#one-version)),
then reload your project in your IDE.

## 3. Tell the engine about it

The engine finds your class through a small text file. It is called a **listeners file**, because the class in it
listens for the moments the game goes through, like `onPreInit`. Create it from your IDE, so you can see its exact
name, with no file extension:

```text
src/main/resources/META-INF/crystalgraphics/listeners
```

with this one line in it:

<!-- example: examples/animation/first-steps/src/main/resources/META-INF/crystalgraphics/listeners#listeners -->
```text
client com.example.zombiemod.client.ZombieModClient
```

`client` means the class is loaded on a player's game only, never on a server.

Then name the key for the Controls screen, in your language file. A key declared as `zombiemod:wave` is named by
`key.zombiemod.wave`, and the group `zombiemod:keys` by `key.category.zombiemod.keys`:

<!-- example: examples/animation/first-steps/src/main/resources/assets/zombiemod/lang/en_us.json -->
```json title="src/main/resources/assets/zombiemod/lang/en_us.json"
{
  "key.zombiemod.wave": "Make zombies wave",
  "key.category.zombiemod.keys": "Zombie Mod"
}
```

> [!NOTE]
> Before Minecraft 1.13 the language file is `lang/en_US.lang`, one `name=text` a line:
> `key.zombiemod.wave=Make zombies wave`.

**You should see:** when you start the development client, this line in the log, in your IDE's Run panel:

```text
[crystalgraphics] listeners: client com.example.zombiemod.client.ZombieModClient (from ...)
```

**If you don't:** the file is in the wrong place or its name is wrong. It must be exactly
`META-INF/crystalgraphics/listeners`, with no `.txt` on the end.

## 4. Make them wave

In the development client, make a world in creative mode, where zombies leave you alone. Then, in chat:

```text
/time set night
/summon minecraft:zombie ~3 ~ ~
/summon minecraft:zombie ~3 ~ ~2
/summon minecraft:zombie ~3 ~ ~-2
```

Night keeps them from burning in the sun. Close the chat and press **G**.

> [!NOTE]
> Before Minecraft 1.11 the zombie is `Zombie`: `/summon Zombie ~3 ~ ~`.

**You should see:** each zombie raises its right arm and waves it over its head, its head tilting in time, while it
wanders as usual. Press **G** again and their arms come down.

![Three zombies side by side, waving with their right arms](img/zombies-wave.webp)
<!-- remake: as the picture at the top -->

**If you don't:**

- Nothing moves: press G with the chat closed. Keys do nothing while a screen is open.
- Some wave and some don't: G only reaches zombies within 16 blocks of you, and a zombie that wandered off keeps waving.
  Stand close to them all and press G again.
- The log says `this Minecraft version cannot move its own models`: you are on Forge 1.13.2 or 1.14.3, the two
  versions where the engine cannot move Minecraft's models. Use any other version.

## What you just did

- A **clip** is a recorded movement in a file. You loaded one with `CgMeshLoader.sequences`.
- **`CgVanillaPoses`** lets the engine move a vanilla mob's body: `play` takes it over, `stop` gives it back.
- A **listeners file** tells the engine which of your classes to start, and on which side.

## Try it yourself

1. Make the zombies wave twice as fast.
2. Make skeletons wave too.
3. Make each zombie wave once instead of forever. What happens when the clip ends?

<details>
<summary>Answers</summary>

1. Every animation has a speed: `CgVanillaPoses.play(id).play(wave).rate(2f);`
2. A skeleton's body has the same parts as a zombie's (a head, a body, two arms and two legs), so the clip fits it.
   Keep both types: `String type = entities.type(id);` then
   `if (!"minecraft:zombie".equalsIgnoreCase(type) && !"minecraft:skeleton".equalsIgnoreCase(type)) return;`
3. `.play(wave, false)` plays it once. A clip played once holds its last moment, so the zombie freezes with its arm up
   until you press G again and `stop` hands it back.

</details>

## Next

[Make a mob look at the player](look-at-the-player.md): the waving zombies turn their heads to follow you. It is a task
page: the whole code at once, then how it works, rather than steps. Everything else animation can do is on
[the animation overview](README.md).
