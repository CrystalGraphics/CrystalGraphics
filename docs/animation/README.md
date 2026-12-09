---
title: Animation
description: Make characters and mobs move. Play recorded movements, mix them by what the character is doing, and turn heads, plant feet and swing tails as the game happens.
sidebar_position: 2
kind: overview
---

# Animation

Animation makes bodies move: Minecraft's own mobs, or models of your own. You play recorded movements on them, mix them
by what the character is doing, and adjust them as the game happens, like a head that turns to watch the player.

![Zombies waving at the player, their right arms swinging over their heads](img/zombies-wave.webp)
<!-- remake: as first-steps.md's top picture -->

## Why you'd want it

Minecraft's mobs can only move the way the game moves them. With this, a zombie can wave, a boss can wind up a
punch, and a character of your own can run, jump, swim and fight with movements an artist made. It works the same on
every Minecraft version and loader the engine supports, and the server can follow along too.

If all you need is a block that spins or an item that bobs, you don't need any of this: Minecraft's own model
animations do that more simply.

## The big picture

- **Clip**: one recorded movement, saved in a file, like a flip book: a wave, a run, a punch.
- **Bones**: the parts of a body a clip moves. Minecraft's zombie has a head, a body, two arms and two legs.
- **Animation graph**: a recipe that decides, every frame, which clips play and how they mix.
- **Variables**: values your code hands the graph, such as how fast the character runs or where the player stands.
- **Actor**: a Minecraft entity drawn with a model of your own instead of its usual one.

## Start here

[Make zombies wave](first-steps.md): press a key and every zombie near you waves. Your first clip, in about 15
minutes.

## Everything in this subject

- [Make a mob look at the player](look-at-the-player.md): a head that follows you, with a limit on how far it turns.
- [Animation graph nodes](reference/nodes.md): every node a graph file can use, and its keys.

These pages go deeper, and are being rewritten in the same style:

- Lessons, in order: [play a clip on your own model](start/1-play-a-clip.md),
  [a character that runs and jumps](start/2-a-character-that-runs-and-jumps.md),
  [a punch with a hit window](start/3-a-punch-with-a-hit-window.md),
  [your Blockbench model](start/4-your-blockbench-model.md), [your Blender character](start/5-your-blender-character.md),
  [someone else's animations on your model](start/6-someone-elses-animations-on-your-model.md),
  [a Minecraft mob that moves like your character](start/7-a-minecraft-mob-that-moves-like-your-character.md).
- Graphs: [graphs and variables](guides/graphs-and-variables.md), [state machines](guides/state-machines.md),
  [transitions and blending](guides/transitions-and-blending.md), [blend spaces](guides/blend-spaces.md),
  [sync groups](guides/sync-groups.md), [layers and masks](guides/layers-and-masks.md),
  [additive clips and aim offsets](guides/additive-and-aim-offsets.md).
- Clips and moves: [clips](guides/clips.md), [montages and slots](guides/montages-and-slots.md),
  [notifies and events](guides/notifies-and-events.md), [root motion](guides/root-motion.md),
  [motion warping](guides/motion-warping.md), [locomotion](guides/locomotion.md).
- Bones placed by the game: [IK and look-at](guides/ik-and-look-at.md),
  [springs, hair and cloth](guides/springs-hair-and-cloth.md).
- Characters and entities: [retargeting](guides/retargeting.md), [actors](guides/actors.md),
  [entity variables](guides/entity-variables.md), [reactions and locks](guides/reactions-and-locks.md),
  [held items and item layers](guides/held-items-and-item-layers.md), [Minecraft's own models](guides/vanilla-models.md),
  [root motion that moves the entity](guides/root-motion-moves-the-entity.md),
  [servers and networking](guides/servers-and-networking.md), [debugging](guides/debugging.md).
- For artists: [naming conventions](authoring/naming-conventions.md), [the export checklist](authoring/checklist.md).
- How it runs: [the frame](concepts/the-frame.md), [weights and relevance](concepts/weights-and-relevance.md).
- Lookup: [every file key](reference/assets.md), [every variable](reference/variables.md), [the glossary](glossary.md).

Giving an entity data of your own, tags and saved state is [entities](../entities/README.md).
