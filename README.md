# Uranium NOVA

A combat and utility client for Minecraft 26.1.2 – 26.3 (Fabric). It loads into a game that's already running, so there's no mod folder to set up.

![The Uranium window](lab/uranium-injector-manage.png)

## Get it

Download **Uranium.zip** from the [latest release](https://github.com/issa-un/uranium-client/releases/latest) and unzip it. It comes with its own Java. Already have Uranium? Open it and press **Download update**.

## How to use it

1. Start Minecraft with Fabric and wait for the main menu.
2. Open **Uranium.exe**, pick Minecraft and click **Open GUI**.
3. In the game, press **Numpad 8**. Left-click a module to turn it on, right-click it for settings, middle-click it to give it a key.

> Inject once per game launch. To load a new version, restart Minecraft first or Unload.

## What's inside

| | |
|---|---|
| **Combat** | Trigger Bot, Kill Aura, Aim Assist, Aim Lock, Auto Bow, Anchor Crystal, Reach, Hit Bot, Hit Select, Drag Click, W-Tap, Jump Reset, Auto Jump, Sword Block, Auto Weapon, Auto Rod, Rod Swap, Knockback Displacement, Play Style, Ally Filter |
| **Mace** | Mace Swap, Spear Mace, Slam Combo, Spear Dash, Reach Swap, Auto Stun, Target Strafe, Elytra Mace, Elytra Swap |
| **Heal** | Auto Totem, Auto Gapple, Auto Pot, Pot Refill, Auto Armor, Auto Buff, Buff Refresh, Auto Debuff, Heal Chain |
| **Cart** | Crossbow Cart, Bow Cart, Anti Cart |
| **Clutch** | MLG Water, Wind Clutch, Pearl Catch, Quick Throw, No Fall, Flight, Web Escape, Auto Web |
| **Hunt** | Base Finder, Chunk Trails, Highway Helper, Base Guard, Auto Reconnect, Archive |
| **Utility** | World Atlas, Block Search, Entity Search, Free Cam, Macros, No Debuffs, Fullbright, Zoom, Weather, Auto Tool, Fast Use, Auto Eat, Auto Fish and more |
| **SkyBlock** | Helpers that only show information |
| **HUD** | Custom HUD you write yourself, Combat Stats, Target HUD, Radar, Armor HUD, Health Tags, Pop Chams and more |

Every module has a one-line description in the menu, and the full guide is in [HOW-TO-USE.txt](share/HOW-TO-USE.txt). Settings save automatically.

## Before you use it

Most servers don't allow clients like this and ban for it. Use it in your own worlds and on servers that allow it.

## Build it yourself

Use the Java 25 that comes with the Minecraft Launcher, then run `gradle jar`. The jar lands in `build/libs`, and `gradle packageZip` makes the full zip in `dist`.

## License

[GPL-3.0](LICENSE). Kill Aura's Wurst mode is adapted from [Wurst](https://github.com/Wurst-Imperium/Wurst7) by Wurst-Imperium; see [NOTICE](NOTICE). Not made by or connected with Mojang or Microsoft.
