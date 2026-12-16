# Uranium NOVA

Client for Minecraft 26.1.2 to 26.3 (Fabric). It injects into the game while it's running, no mods folder needed.

![Uranium](lab/uranium-injector-manage.png)

## Download

Get `Uranium.zip` from [releases](../../releases/latest). Java is included.

If you already have Uranium, open it and press Download update.

## How to use

1. Start Minecraft with Fabric and wait for the main menu
2. Open `Uranium.exe` and click Inject
3. Press Numpad 8 in game

Left click turns a module on, right click opens its settings, middle click gives it a key.

Only inject once per launch. Restart the game before you inject again.

## Modules

**Combat:** Trigger Bot, Kill Aura, Aim Assist, Aim Lock, Auto Bow, Anchor Crystal, Reach, Hit Bot, Hit Select, Drag Click, W-Tap, Jump Reset, Auto Jump, Sword Block, Auto Weapon, Auto Rod, Rod Swap, Knockback Displacement, Play Style, Ally Filter

**Mace:** Mace Swap, Spear Mace, Slam Combo, Spear Dash, Reach Swap, Auto Stun, Target Strafe, Elytra Mace, Elytra Swap

**Heal:** Auto Totem, Auto Gapple, Auto Pot, Pot Refill, Auto Armor, Auto Buff, Buff Refresh, Auto Debuff, Heal Chain

**Cart:** Crossbow Cart, Bow Cart, Anti Cart

**Clutch:** MLG Water, Wind Clutch, Pearl Catch, Quick Throw, No Fall, Flight, Web Escape, Auto Web

**Hunt:** Base Finder, Chunk Trails, Highway Helper, Base Guard, Auto Reconnect, Archive

**Utility:** World Atlas, Block Search, Entity Search, Free Cam, Macros, No Debuffs, Fullbright, Zoom, Weather, Auto Tool, Fast Use, Auto Eat, Auto Fish

**HUD:** Custom HUD, Combat Stats, Target HUD, Radar, Armor HUD, Health Tags, Pop Chams

There are also SkyBlock helpers. They only show info.

What every module does: [HOW-TO-USE.txt](share/HOW-TO-USE.txt)

Most servers ban for clients like this. Use it where it's allowed.

## Building

Run `gradle jar` with the Java 25 from the Minecraft Launcher. The jar ends up in `build/libs`. `gradle packageZip` makes the full zip.

## License

[GPL-3.0](LICENSE). Kill Aura's Wurst mode comes from [Wurst](https://github.com/Wurst-Imperium/Wurst7), see [NOTICE](NOTICE). Not affiliated with Mojang or Microsoft.
