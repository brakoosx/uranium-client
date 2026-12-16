package app;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;

/**
 * What the menu shows: every category, its modules and their settings, read live from the
 * modules so the menu always shows the current state. The menu only lays these out.
 */
final class Modules {
    /** A setting row under a module. */
    sealed interface Row permits Toggle, Choice, Bind, Action, Slider, Shown {}

    /** On or off, shown as a switch. */
    record Toggle(String label, BooleanSupplier on, Runnable flip, Runnable more, BooleanSupplier open)
            implements Row {
        Toggle(String label, BooleanSupplier on, Runnable flip) {
            this(label, on, flip, null, null);
        }
    }

    /** One of a few values; clicking opens a dropdown of them (found by stepping through). */
    record Choice(String label, Supplier<String> value, Runnable next) implements Row {}

    /** A key or mouse button; clicking waits for the next press. */
    record Bind(String label, Supplier<String> value, BooleanSupplier awaiting, Runnable await) implements Row {}

    /** A button. */
    record Action(Supplier<String> label, Runnable run) implements Row {}

    /** A number on a track: drag it (a range has a min and a max knob); right-click resets it. */
    record Slider(String label, Num num) implements Row {}

    /** A setting that only shows while it matters (like the sliders of one aim mode). */
    record Shown(BooleanSupplier when, Row row) implements Row {}

    /** The settings to show right now: hidden ones left out. */
    static List<Row> visible(List<Row> rows) {
        List<Row> out = new java.util.ArrayList<>();
        for (Row row : rows) {
            if (row instanceof Shown shown) {
                if (shown.when().getAsBoolean()) {
                    out.add(shown.row());
                }
            } else {
                out.add(row);
            }
        }
        return out;
    }

    record Module(String name, String about, BooleanSupplier on, Runnable flip, List<Row> settings) {}

    record Category(String name, String icon, int color, List<Module> modules) {}

    private Modules() {}

    /** The SkyBlock tab: the chat helper, the route recorder (own worlds) and every helper. */
    private static List<Module> skyBlock(Minecraft minecraft) {
        List<Module> out = new java.util.ArrayList<>();
        out.add(new Module("SkyBlock Mode", "Every SkyBlock helper in one panel, plus prices, chest profit and charts",
                SkyBlockMode::isEnabled, SkyBlockMode::toggleEnabled, SkyBlockMode.rows()));
        out.add(new Module("Chat Helper", "Type ?question in chat: a SkyBlock veteran answers on your screen only",
                SkyBlockChat::isEnabled, SkyBlockChat::toggleEnabled, List.of(
                new Action(() -> "Read the knowledge again", SkyBlockChat::reload))));
        out.add(new Module("Crop Breaker", "Own worlds only: look at a fully grown crop and it breaks it",
                CropBreaker::isEnabled, CropBreaker::toggleEnabled, List.of()));
        out.add(new Module("Route Recorder", "Own worlds only: record farm or mine routes and play them on a loop",
                RouteRecorder::isEnabled, RouteRecorder::toggleEnabled, List.of(
                new Choice("Record into", RouteRecorder::recordIntoLabel, RouteRecorder::cycleRecordInto),
                new Action(RouteRecorder::recordLabel, () -> RouteRecorder.toggleRecording(minecraft)),
                new Action(RouteRecorder::playLabel, () -> RouteRecorder.togglePlaying(minecraft)),
                new Choice("Switch routes by", RouteRecorder::modeLabel, RouteRecorder::cycleMode),
                new Shown(() -> RouteRecorder.mode() == 1, new Slider("Switch below", RouteRecorder.SWITCH_BELOW)),
                new Toggle("Storage route (4) when full", RouteRecorder::isStorageRoute,
                        RouteRecorder::toggleStorageRoute))));
        return out;
    }

    /** The menu's categories, minus any the connection check hid on this server. */
    static List<Category> categories(Minecraft minecraft) {
        return allCategories(minecraft).stream().filter(c -> Calibration.shows(c.name())).toList();
    }

    private static List<Category> allCategories(Minecraft minecraft) {
        boolean hud = UraniumHud.isAvailable();
        return List.of(
                new Category("Combat", "C", 0xFF39FF14, List.of(
                        new Module("Play Style", "Calm or Cracked: how fast and uneven the aim and timing are",
                                PlayStyle::isCracked, PlayStyle::toggle, List.of(
                                new Choice("Style", PlayStyle::label, PlayStyle::toggle),
                                new Action(() -> HandProfile.isMeasured() ? "Mouse test again" : "Take the mouse test",
                                        () -> Mc.setScreen(minecraft, new MouseTestScreen())),
                                new Action(() -> HandProfile.isMeasured() ? "Back to an average hand" : "Using an average hand",
                                        () -> {
                                            HandProfile.reset();
                                            Settings.save(minecraft);
                                        }))),
                        new Module("Trigger Bot", "Hits what you look at when the hit will count",
                                TriggerBot::isEnabled, TriggerBot::toggleEnabled, List.of(
                                new Toggle("Wait for crits", TriggerBot::isCritWait, TriggerBot::toggleCritWait),
                                new Toggle("Auto", TriggerBot::isAuto, TriggerBot::toggleAuto, TriggerBot::toggleAutoOpen, TriggerBot::isAutoOpen),
                                new Shown(TriggerBot::isAutoOpen, new Toggle("  Off holding: Wind charge", () -> TriggerBot.offHolding(TriggerBot.WIND), () -> TriggerBot.flipOffHolding(TriggerBot.WIND))),
                                new Shown(TriggerBot::isAutoOpen, new Toggle("  Off holding: Ender pearl", () -> TriggerBot.offHolding(TriggerBot.PEARL), () -> TriggerBot.flipOffHolding(TriggerBot.PEARL))),
                                new Shown(TriggerBot::isAutoOpen, new Toggle("  Off holding: Food", () -> TriggerBot.offHolding(TriggerBot.FOOD), () -> TriggerBot.flipOffHolding(TriggerBot.FOOD))),
                                new Shown(TriggerBot::isAutoOpen, new Toggle("  Off holding: Blocks", () -> TriggerBot.offHolding(TriggerBot.BLOCKS), () -> TriggerBot.flipOffHolding(TriggerBot.BLOCKS))),
                                new Shown(TriggerBot::isAutoOpen, new Toggle("  Off holding: Bow or crossbow", () -> TriggerBot.offHolding(TriggerBot.BOW), () -> TriggerBot.flipOffHolding(TriggerBot.BOW))),
                                new Shown(TriggerBot::isAutoOpen, new Toggle("  Off holding: Potions", () -> TriggerBot.offHolding(TriggerBot.POTION), () -> TriggerBot.flipOffHolding(TriggerBot.POTION))),
                                new Shown(TriggerBot::isAutoOpen, new Toggle("  Counts: Jumping", () -> TriggerBot.sign(TriggerBot.S_JUMP), () -> TriggerBot.flipSign(TriggerBot.S_JUMP))),
                                new Shown(TriggerBot::isAutoOpen, new Toggle("  Counts: Switching slots", () -> TriggerBot.sign(TriggerBot.S_SWITCH), () -> TriggerBot.flipSign(TriggerBot.S_SWITCH))),
                                new Shown(TriggerBot::isAutoOpen, new Toggle("  Counts: Swinging", () -> TriggerBot.sign(TriggerBot.S_SWING), () -> TriggerBot.flipSign(TriggerBot.S_SWING))),
                                new Shown(TriggerBot::isAutoOpen, new Toggle("  Counts: Getting hit", () -> TriggerBot.sign(TriggerBot.S_HURT), () -> TriggerBot.flipSign(TriggerBot.S_HURT))),
                                new Shown(TriggerBot::isAutoOpen, new Toggle("  Counts: Sprinting at them", () -> TriggerBot.sign(TriggerBot.S_CHASE), () -> TriggerBot.flipSign(TriggerBot.S_CHASE))),
                                new Slider("Chance", TriggerBot.CHANCE),
                                new Toggle("Random delay", TriggerBot::isRandomDelay, TriggerBot::toggleRandomDelay),
                                new Slider("Delay", TriggerBot.DELAY))),
                        new Module("Kill Aura", "Hits players around you (Wurst) or turns to the one in front and hits (Legit)",
                                KillAura::isEnabled, KillAura::toggleEnabled, List.of(
                                new Choice("Mode", KillAura::modeLabel, KillAura::cycleMode),
                                new Shown(KillAura::isWurstMode, new Slider("Range", WurstAura.RANGE)),
                                new Shown(KillAura::isWurstMode, new Slider("Speed (0 = auto)", WurstAura.SPEED)),
                                new Shown(KillAura::isWurstMode, new Slider("Speed randomization", WurstAura.RANDOM_MS)),
                                new Shown(KillAura::isWurstMode, new Choice("Priority", WurstAura::priorityLabel, WurstAura::cyclePriority)),
                                new Shown(KillAura::isWurstMode, new Slider("FOV", WurstAura.FOV)),
                                new Shown(KillAura::isWurstMode, new Choice("Aim at", WurstAura::aimLabel, WurstAura::cycleAim)),
                                new Shown(KillAura::isWurstMode, new Choice("Swing", WurstAura::swingLabel, WurstAura::cycleSwing)),
                                new Shown(KillAura::isWurstMode, new Toggle("Damage indicator", WurstAura::isDamageIndicator, WurstAura::toggleDamageIndicator)),
                                new Shown(KillAura::isWurstMode, new Toggle("Check line of sight", WurstAura::isLineOfSight, WurstAura::toggleLineOfSight)),
                                new Shown(() -> !KillAura.isWurstMode(), new Slider("Range", KillAura.RANGE)),
                                new Shown(() -> !KillAura.isWurstMode(), new Slider("Rotation speed", KillAura.SPEED)),
                                new Shown(() -> !KillAura.isWurstMode(), new Slider("FOV", KillAura.FOV)),
                                new Shown(() -> !KillAura.isWurstMode(), new Slider("Reaction", KillAura.REACTION)),
                                new Shown(() -> !KillAura.isWurstMode(), new Slider("Chance", KillAura.CHANCE)),
                                new Toggle("Mobs too", KillAura::isMobs, KillAura::toggleMobs),
                                new Choice("Stop after", KillAura::stopAfterLabel, KillAura::cycleStopAfter),
                                new Toggle("Light up weapon", WeaponGlow::isEnabled, WeaponGlow::toggleEnabled))),
                        new Module("Hit Bot", "Clicks at your CPS while a player is under your crosshair",
                                OldHitBot::isEnabled, OldHitBot::toggleEnabled, List.of(
                                new Slider("CPS", OldHitBot.CPS),
                                new Toggle("Players only", OldHitBot::isPlayersOnly, OldHitBot::togglePlayersOnly),
                                new Toggle("Reach gate", OldHitBot::isReachGate, OldHitBot::toggleReachGate),
                                new Toggle("Block hit", OldHitBot::isBlockHit, OldHitBot::toggleBlockHit),
                                new Shown(OldHitBot::isBlockHit, new Slider("  Block time", OldHitBot.BLOCK_TIME)),
                                new Shown(OldHitBot::isReachGate, new Slider("  Reach", OldHitBot.REACH)),
                                new Toggle("Sword or axe only", OldHitBot::isWeaponOnly, OldHitBot::toggleWeaponOnly),
                                new Toggle("While holding attack", OldHitBot::isHoldOnly, OldHitBot::toggleHoldOnly),
                                new Toggle("Macro mode", OldHitBot::isMacro, OldHitBot::toggleMacro),
                                new Toggle("Slot after pot", OldHitBot::isSwordAfterPot, OldHitBot::toggleSwordAfterPot),
                                new Shown(OldHitBot::isSwordAfterPot, new Slider("  Slot", OldHitBot.AFTER_POT_SLOT)),
                                new Toggle("Shake camera", OldHitBot::isShake, OldHitBot::toggleShake),
                                new Shown(OldHitBot::isShake, new Slider("Shake strength", OldHitBot.SHAKE)))),
                        new Module("Aim Lock", "A small pull toward a player, then holds you on them until you hit",
                                AimLock::isEnabled, AimLock::toggleEnabled, List.of(
                                new Slider("Nudge speed", AimLock.NUDGE_SPEED),
                                new Slider("Nudge angle", AimLock.NUDGE_ANGLE),
                                new Slider("Range", AimLock.RANGE),
                                new Slider("Longest lock", AimLock.LONGEST),
                                new Slider("Free after hit", AimLock.FREE_AFTER),
                                new Toggle("Any item", AimLock::isAnyItem, AimLock::toggleAnyItem))),
                        new Module("Auto Bow", "Your arrows go at a player; Sensitivity is how close you have to aim",
                                AutoBow::isEnabled, AutoBow::toggleEnabled, List.of(
                                new Slider("Sensitivity", AutoBow.SENSITIVITY),
                                new Toggle("Monsters too", AutoBow::isMobs, AutoBow::toggleMobs),
                                new Action(AutoBow::bowLabel, () -> AutoBow.tellBow(minecraft)))),
                        new Module("Aim Assist", "Hold Left Alt to pull your aim onto a player",
                                AimAssist::isEnabled, AimAssist::toggleEnabled, List.of(
                                new Bind("Key", () -> bindLabel(AimAssist.keyCode(), AimAssist.mouseButton()),
                                        AimAssist::isAwaitingBinding, AimAssist::awaitBinding),
                                new Choice("Key mode", AimAssist::keyModeLabel, AimAssist::cycleKeyMode),
                                new Choice("Aim mode", AimAssist::modeLabel, AimAssist::cycleMode),
                                new Choice("Tracking", AimAssist::trackingLabel, AimAssist::cycleTracking),
                                new Shown(() -> AimAssist.mode() == 0, new Slider("Speed", AimAssist.SPEED)),
                                new Shown(() -> AimAssist.mode() == 2, new Slider("Speed", AimAssist.HUMAN_SPEED)),
                                new Shown(() -> AimAssist.mode() == 2, new Slider("Reaction", AimAssist.REACTION)),
                                new Shown(() -> AimAssist.mode() == 2, new Slider("Overshoot", AimAssist.OVERSHOOT)),
                                new Toggle("Drift Lock", AimAssist::isDriftLock, AimAssist::toggleDriftLock),
                                new Shown(() -> AimAssist.mode() != 1, new Slider("Prediction", AimAssist.PREDICTION)),
                                new Slider("Range", AimAssist.RANGE),
                                new Shown(() -> AimAssist.mode() != 1, new Slider("FOV", AimAssist.FOV)),
                                new Shown(() -> AimAssist.mode() != 1,
                                        new Choice("Aim at", AimAssist::aimAtLabel, AimAssist::cycleAimAt)),
                                new Toggle("Vertical aim", AimAssist::isVertical, AimAssist::toggleVertical),
                                new Shown(() -> AimAssist.mode() != 1,
                                        new Slider("Ignore mouse input", AimAssist.IGNORE_MOUSE)),
                                new Toggle("Check line of sight", AimAssist::isLineOfSight,
                                        AimAssist::toggleLineOfSight),
                                new Toggle("Aim while blocking", AimAssist::isWhileBlocking,
                                        AimAssist::toggleWhileBlocking),
                                new Toggle("Ignore invisible", AimAssist::isIgnoreInvisible,
                                        AimAssist::toggleIgnoreInvisible),
                                new Toggle("Ignore creative", AimAssist::isIgnoreCreative,
                                        AimAssist::toggleIgnoreCreative),
                                new Shown(() -> AimAssist.mode() != 1,
                                        new Toggle("Ground too", AimAssist::isGround, AimAssist::toggleGround)))),
                        new Module("Hit Select", "Holds your click until their hit immunity is over",
                                HitSelect::isEnabled, HitSelect::toggleEnabled, List.of(
                                new Slider("Hold cap", HitSelect.HOLD_CAP))),
                        new Module("Drag Click", "Hold a mouse button to drag click. Your CPS counter sees the clicks",
                                DragClick::isEnabled, DragClick::toggleEnabled, List.of(
                                new Choice("Button", DragClick::buttonsLabel, DragClick::cycleButtons),
                                new Slider("CPS", DragClick.CPS))),
                        new Module("Knockback Displacement", "Your sprint hit pushes them into a hazard, or keeps them in your path",
                                KnockbackDisplacement::isEnabled, KnockbackDisplacement::toggleEnabled, List.of(
                                new Choice("Push", KnockbackDisplacement::modeLabel, KnockbackDisplacement::cycleMode),
                                new Slider("Max turn", KnockbackDisplacement.MAX_TURN))),
                        new Module("W-Tap", "Sprint reset after every hit",
                                WTap::isEnabled, WTap::toggleEnabled, List.of(
                                new Choice("Trigger", WTap::triggerLabel, WTap::toggleAnyAttack),
                                new Choice("Mode", WTap::modeLabel, WTap::cycleMode),
                                new Toggle("Only sprint hits", WTap::isOnlySprintHits, WTap::toggleOnlySprintHits),
                                new Toggle("Hit confirm", WTap::isHitConfirm, WTap::toggleHitConfirm),
                                new Slider("Chance", WTap.CHANCE),
                                new Slider("Reaction", WTap.REACTION),
                                new Slider("Length", WTap.LENGTH))),
                        new Module("Jump Reset", "Jumps as knockback hits you, for less knockback",
                                JumpReset::isEnabled, JumpReset::toggleEnabled, List.of(
                                new Toggle("Only sprinting", JumpReset::isOnlyWhileSprinting,
                                        JumpReset::toggleOnlyWhileSprinting))),
                        new Module("Auto Jump", "Jumps for you when you land",
                                AutoJump::isEnabled, AutoJump::toggleEnabled, List.of(
                                new Choice("When", AutoJump::whenLabel, AutoJump::cycleWhen),
                                new Shown(() -> AutoJump.when() == 0, new Slider("Range", AutoJump.RANGE)),
                                new Slider("Hold", AutoJump.HOLD),
                                new Toggle("Wait for crits", AutoJump::isWaitCrits, AutoJump::toggleWaitCrits),
                                new Toggle("Axe only", AutoJump::isAxeOnly, AutoJump::toggleAxeOnly))),
                        new Module("Sword Block", "Right click blocks with your sword like in 1.8",
                                SwordBlock::isEnabled, SwordBlock::toggleEnabled, List.of()),
                        new Module("Auto Weapon", "Switches to your best weapon when you hit with a tool",
                                AutoWeapon::isEnabled, AutoWeapon::toggleEnabled, List.of(
                                new Choice("Trigger", AutoWeapon::triggerLabel, AutoWeapon::toggleAnyAttack),
                                new Slider("Chance", AutoWeapon.CHANCE),
                                new Slider("Swap delay", AutoWeapon.SWAP_DELAY),
                                new Slider("Hit delay", AutoWeapon.HIT_DELAY))),
                        new Module("Auto Rod", "Rods a player running at you, then back to your sword",
                                PvpAuto::isAutoRod, PvpAuto::toggleAutoRod, List.of()),
                        new Module("Rod Swap", "Casts your rod and swaps back, on one key",
                                PvpKeys::isRodEnabled, PvpKeys::toggleRod, List.of(
                                new Bind("Key", () -> PvpKeys.isAwaitingRod() ? "Press a key..."
                                        : bindLabel(PvpKeys.rodKey(), PvpKeys.rodMouse()),
                                        PvpKeys::isAwaitingRod, PvpKeys::awaitRod),
                                new Slider("Rod time", PvpKeys.ROD_TIME))),
                        new Module("Ally Filter", "Never hits players on your team",
                                UraniumHud::isAllyFilter, UraniumHud::toggleAllyFilter, List.of()),
                        new Module("Reach", "Hit players and mobs from farther away (up to 6 blocks, the most a server takes)",
                                Reach::isEnabled, Reach::toggleEnabled, List.of(
                                new Slider("Reach", Reach.ENTITY),
                                new Toggle("Blocks too", Reach::isBlocks, Reach::toggleBlocks))),
                        new Module("Anchor Crystal", "Place an anchor or obsidian: silent swaps charge and blow it, or crystal it",
                                AnchorCrystal::isEnabled, AnchorCrystal::toggleEnabled, List.of(
                                new Toggle("Macro mode", AnchorCrystal::isMacro, AnchorCrystal::toggleMacro),
                                new Toggle("Anchor", AnchorCrystal::isAnchor, AnchorCrystal::toggleAnchor),
                                new Toggle("Crystal on obsidian", AnchorCrystal::isCrystal, AnchorCrystal::toggleCrystal),
                                new Shown(AnchorCrystal::isCrystal, new Slider("  Speed", AnchorCrystal.SPEED)))))),
                new Category("Heal", "H", 0xFFB388FF, List.of(
                        new Module("Auto Pot", "Throws a healing pot when your health gets low",
                                AutoPot::isEnabled, AutoPot::toggleEnabled, List.of(
                                new Slider("Health", AutoPot.HEALTH),
                                new Toggle("To full", AutoPot::isToFull, AutoPot::toggleToFull),
                                new Toggle("Regen skip", AutoPot::isRegenSkip, AutoPot::toggleRegenSkip),
                                new Choice("Throw at", AutoPot::throwAtLabel, AutoPot::cycleThrowAt),
                                new Choice("Speed", AutoPot::speedLabel, AutoPot::cycleSpeed),
                                new Toggle("Macro mode", AutoPot::isMacro, AutoPot::toggleMacro),
                                new Shown(() -> AutoPot.speed() == 2, new Slider("Delay", AutoPot.DELAY)),
                                new Slider("Cooldown", AutoPot.COOLDOWN))),
                        new Module("Pot Refill", "Moves healing pots from your inventory to your hotbar",
                                PotRefill::isEnabled, PotRefill::toggleEnabled, List.of(
                                new Toggle("Auto when out", PotRefill::isAuto, PotRefill::toggleAuto),
                                new Toggle("Wait for clear", PotRefill::isWaitForClear, PotRefill::toggleWaitForClear),
                                InvGuard.quietToggle("Only when I'm still", "potRefill"),
                                new Shown(PotRefill::isWaitForClear, new Slider("  Clear range", PotRefill.CLEAR_RANGE)),
                                new Bind("Key", () -> PotRefill.isAwaitingBinding() ? "Press a key..."
                                        : bindLabel(PotRefill.keyCode(), PotRefill.mouseButton()),
                                        PotRefill::isAwaitingBinding, PotRefill::awaitBinding),
                                new Slider("Speed", PotRefill.SPEED))),
                        new Module("Auto Buff", "Throw one pot looking down and it throws your other buffs too",
                                PotChain::isEnabled, PotChain::toggleEnabled, List.of(
                                new Slider("Gap", PotChain.GAP))),
                        new Module("Buff Refresh", "Throws your speed, strength or fire res pot again when it runs out",
                                PvpAuto::isBuff, PvpAuto::toggleBuff, List.of(
                                new Toggle("Speed", PvpAuto::isBuffSpeed, PvpAuto::toggleBuffSpeed),
                                new Toggle("Strength", PvpAuto::isBuffStrength, PvpAuto::toggleBuffStrength),
                                new Toggle("Fire resistance", PvpAuto::isBuffFire, PvpAuto::toggleBuffFire),
                                new Slider("Refresh", PvpAuto.REFRESH))),
                        new Module("Auto Debuff", "Throws slowness, poison or weakness at the player you aim at",
                                PvpAuto::isDebuff, PvpAuto::toggleDebuff, List.of(
                                new Slider("Recast", PvpAuto.RECAST))),
                        new Module("Heal Chain", "Eats a gapple then throws a healing pot, on one key",
                                PvpKeys::isHealEnabled, PvpKeys::toggleHeal, List.of(
                                new Bind("Key", () -> PvpKeys.isAwaitingHeal() ? "Press a key..."
                                        : bindLabel(PvpKeys.healKey(), PvpKeys.healMouse()),
                                        PvpKeys::isAwaitingHeal, PvpKeys::awaitHeal))),
                        new Module("Auto Gapple", "Eats a golden apple when your health is low",
                                AutoGapple::isEnabled, AutoGapple::toggleEnabled, List.of(
                                new Choice("Health", AutoGapple::healthLabel, AutoGapple::cycleHealth),
                                new Toggle("Hit streak", AutoGapple::isHitStreak, AutoGapple::toggleHitStreak))),
                        new Module("Auto Totem", "Keeps a totem in your offhand",
                                AutoTotem::isEnabled, AutoTotem::toggleEnabled, List.of(
                                new Choice("Mode", AutoTotem::modeLabel, AutoTotem::cycleMode),
                                new Slider("Reaction", AutoTotem.REACTION),
                                new Slider("Step delay", AutoTotem.STEP_DELAY))),
                        new Module("Auto Armor", "Puts on spare armor when a piece breaks",
                                AutoArmor::isEnabled, AutoArmor::toggleEnabled, List.of(
                                new Toggle("Swap worn", AutoArmor::isSwapWorn, AutoArmor::toggleSwapWorn),
                                new Shown(AutoArmor::isSwapWorn, new Slider("  Worn", AutoArmor.WORN)),
                                new Toggle("Wait for clear", AutoArmor::isWaitForClear, AutoArmor::toggleWaitForClear),
                                InvGuard.quietToggle("Only when I'm still", "autoArmor"),
                                new Shown(AutoArmor::isWaitForClear, new Slider("  Clear range", AutoArmor.CLEAR_RANGE)),
                                new Slider("Speed", AutoArmor.SPEED))))),
                new Category("Mace", "S", 0xFF76FF03, List.of(
                        new Module("Spear Dash", "Swaps to your spear, lunges and swaps back on one key",
                                SpearDash::isEnabled, SpearDash::toggleEnabled, List.of(
                                new Bind("Key", () -> bindLabel(SpearDash.keyCode(), SpearDash.mouseButton()),
                                        SpearDash::isAwaitingBinding, SpearDash::awaitBinding),
                                new Choice("Lunge from", SpearDash::fromSlotLabel,
                                        SpearDash::cycleFromSlot),
                                new Choice("Dashes", SpearDash::dashCountLabel, SpearDash::cycleDashCount),
                                new Choice("Flat lunge", SpearDash::flatModeLabel, SpearDash::cycleFlatMode),
                                new Toggle("Ready sound", SpearDash::isReadySound, SpearDash::toggleReadySound),
                                new Slider("Swap delay", SpearDash.SWAP_DELAY),
                                new Slider("Jab delay", SpearDash.JAB_DELAY),
                                new Slider("Return", SpearDash.RETURN),
                                new Slider("Chain gap", SpearDash.CHAIN_GAP))),
                        new Module("Reach Swap", "Hits players further away with your spear's 4.5-block reach",
                                ReachSwap::isEnabled, ReachSwap::toggleEnabled, List.of(
                                new Choice("Mode", ReachSwap::modeLabel, ReachSwap::cycleMode),
                                new Slider("Switch back", ReachSwap.SWITCH_BACK))),
                        new Module("Auto Stun", "Axe through a raised shield, then a mace hit while it's down",
                                AutoStun::isEnabled, AutoStun::toggleEnabled, List.of(
                                new Bind("Key", () -> bindLabel(AutoStun.keyCode(), AutoStun.mouseButton()),
                                        AutoStun::isAwaitingBinding, AutoStun::awaitBinding),
                                new Toggle("On attack click", AutoStun::isOnAttackClick, AutoStun::toggleOnAttackClick),
                                new Choice("Trigger", AutoStun::triggerLabel, AutoStun::toggleAnyAttack),
                                new Choice("Axe hits", () -> AutoStun.axeHitsLabel(minecraft), AutoStun::cycleAxeHits),
                                new Toggle("Mace follow-up", AutoStun::isMaceFollowUp, AutoStun::toggleMaceFollowUp),
                                new Shown(AutoStun::isMaceFollowUp,
                                        new Choice("Timing", AutoStun::timingLabel, AutoStun::cycleTiming)),
                                new Slider("Chance", AutoStun.CHANCE),
                                new Slider("Swap delay", AutoStun.SWAP_DELAY),
                                new Slider("Hit delay", AutoStun.HIT_DELAY),
                                new Slider("Between hits", AutoStun.BETWEEN_HITS),
                                new Slider("Axe to mace", AutoStun.AXE_TO_MACE),
                                new Slider("Swap back", AutoStun.SWAP_BACK))),
                        new Module("Mace Swap", "Density mace for big slams, Breach mace for ground hits on armored players",
                                MaceSwap::isEnabled, MaceSwap::toggleEnabled, List.of(
                                new Toggle("Breach on ground", MaceSwap::isGroundBreach, MaceSwap::toggleGroundBreach),
                                new Shown(MaceSwap::isGroundBreach, new Slider("  Breach from armor", MaceSwap.BREACH_ARMOR)),
                                new Toggle("Preswap", MaceSwap::isPreswap, MaceSwap::togglePreswap),
                                new Shown(MaceSwap::isPreswap, new Slider("  Preswap range", MaceSwap.PRESWAP_RANGE)),
                                new Shown(MaceSwap::isPreswap, new Toggle("  Swap back after", MaceSwap::isSwapBack,
                                        MaceSwap::toggleSwapBack)))),
                        new Module("Spear Mace", "After your spear hits, your mace hits right away (or after their hit protection)",
                                SpearMace::isEnabled, SpearMace::toggleEnabled, List.of(
                                new Toggle("Wait for protection", SpearMace::isWaitProtection, SpearMace::toggleWaitProtection))),
                        new Module("Slam Combo", "A sword hit right after your slam, the moment it can count",
                                SlamCombo::isEnabled, SlamCombo::toggleEnabled, List.of()),
                        new Module("Target Strafe", "Steers your fall onto the player below for a slam",
                                TargetStrafe::isEnabled, TargetStrafe::toggleEnabled, List.of()),
                        new Module("Elytra Mace", "Takes your elytra off as you dive at a player, so the hit slams",
                                ElytraMace::isEnabled, ElytraMace::toggleEnabled, List.of(
                                new Toggle("Glide again", ElytraMace::isGlideAgain, ElytraMace::toggleGlideAgain))),
                        new Module("Elytra Swap", "Swaps between elytra and chestplate on one key",
                                ElytraSwap::isEnabled, ElytraSwap::toggleEnabled, List.of(
                                new Bind("Key", () -> bindLabel(ElytraSwap.keyCode(), ElytraSwap.mouseButton()),
                                        ElytraSwap::isAwaitingBinding, ElytraSwap::awaitBinding),
                                new Slider("Swap delay", ElytraSwap.SWAP_DELAY),
                                new Slider("Use delay", ElytraSwap.USE_DELAY),
                                new Slider("Swap back", ElytraSwap.SWAP_BACK),
                                new Toggle("Replace worn-out", ElytraSwap::isReplace, ElytraSwap::toggleReplace),
                                new Shown(ElytraSwap::isReplace, new Slider("  Replace at", ElytraSwap.REPLACE_AT)))))),
                new Category("Cart", "K", 0xFFB2FF59, List.of(
                        new Module("Crossbow Cart", "Places a rail, TNT cart and fire, then shoots it with your crossbow",
                                CrossbowCart::isEnabled, CrossbowCart::toggleEnabled, List.of(
                                new Toggle("Shoot", CrossbowCart::isShoot, CrossbowCart::toggleShoot),
                                new Toggle("Replenish", CrossbowCart::isReplenish, CrossbowCart::toggleReplenish),
                                new Shown(CrossbowCart::isReplenish,
                                        InvGuard.quietToggle("  Only when I'm still", "cartRefill")),
                                new Toggle("Macro mode", Cart::isMacro, Cart::toggleMacro),
                                new Choice("Self guard", SelfBlast::modeLabel, SelfBlast::cycleMode),
                                new Slider("Guard under", CrossbowCart.GUARD_UNDER),
                                new Toggle("Auto reload", CrossbowCart::isAutoReload, CrossbowCart::toggleAutoReload),
                                new Toggle("Hard switch", CrossbowCart::isHardSwitch, CrossbowCart::toggleHardSwitch),
                                new Toggle("Inventory crossbow", InvCrossbow::isEnabled, InvCrossbow::toggleEnabled),
                                new Shown(InvCrossbow::isEnabled,
                                        InvGuard.quietToggle("  Reload swap only when I'm still", "invCrossbow")),
                                new Choice("Sequence speed", Cart::speedLabel, Cart::cycleSpeed),
                                new Toggle("Overload", CrossbowCart::isOverload, CrossbowCart::toggleOverload),
                                new Choice("Look", CrossbowCart::lookLabel, CrossbowCart::cycleLook),
                                new Slider("Delay", CrossbowCart.DELAY),
                                new Slider("Chance", CrossbowCart.CHANCE))),
                        new Module("Bow Cart", "Places a rail and TNT cart where your arrow will land",
                                BowCart::isEnabled, BowCart::toggleEnabled, List.of(
                                new Toggle("Crossbow too", BowCart::isCrossbowToo, BowCart::toggleCrossbowToo),
                                new Toggle("Lowest draw", BowCart::isLowestDraw, BowCart::toggleLowestDraw),
                                new Choice("Look", BowCart::lookLabel, BowCart::cycleLook),
                                new Toggle("Replenish", BowCart::isReplenish, BowCart::toggleReplenish),
                                new Toggle("Macro mode", Cart::isMacro, Cart::toggleMacro),
                                new Toggle("Auto reload", BowCart::isAutoReload, BowCart::toggleAutoReload),
                                new Slider("Delay", BowCart.DELAY),
                                new Slider("Chance", BowCart.CHANCE))),
                        new Module("Anti Cart", "Puts blocks between you and an enemy TNT cart that gets close",
                                AntiCart::isEnabled, AntiCart::toggleEnabled, List.of(
                                new Slider("Range", AntiCart.RANGE),
                                new Slider("Blocks", AntiCart.BLOCKS),
                                new Toggle("Jump block", AntiCart::isJumpBlock, AntiCart::toggleJumpBlock),
                                new Toggle("Alert", AntiCart::isAlert, AntiCart::toggleAlert),
                                new Toggle("Only seen carts", AntiCart::isOnlySeen, AntiCart::toggleOnlySeen),
                                new Shown(AntiCart::isOnlySeen, new Slider("  Reaction", AntiCart.REACTION)),
                                new Toggle("Spider sense", AntiCart::isSpiderSense, AntiCart::toggleSpiderSense),
                                new Slider("Alert range", AntiCart.ALERT_RANGE))))),
                new Category("Clutch", "U", 0xFFC6FF00, List.of(
                        new Module("Quick Throw", "Throws a pearl or wind charge on one key",
                                QuickThrow::isEnabled, QuickThrow::toggleEnabled, List.of(
                                new Bind("Key", () -> bindLabel(QuickThrow.keyCode(), QuickThrow.mouseButton()),
                                        QuickThrow::isAwaitingBinding, QuickThrow::awaitBinding),
                                new Choice("Item", QuickThrow::itemLabel, QuickThrow::cycleItem),
                                new Slider("Swap delay", QuickThrow.SWAP_DELAY),
                                new Slider("Throw delay", QuickThrow.THROW_DELAY),
                                new Slider("Swap back", QuickThrow.SWAP_BACK))),
                        new Module("Pearl Catch", "Sends a wind charge to meet your pearl in the air",
                                PearlCatch::isEnabled, PearlCatch::toggleEnabled, List.of(
                                new Bind("Key", () -> bindLabel(PearlCatch.keyCode(), PearlCatch.mouseButton()),
                                        PearlCatch::isAwaitingBinding, PearlCatch::awaitBinding),
                                new Toggle("On right-click pearl", PearlCatch::isOnRightClick,
                                        PearlCatch::toggleOnRightClick),
                                new Choice("Timing", PearlCatch::timingLabel, PearlCatch::cycleTiming))),
                        new Module("Wind Clutch", "Throws a wind charge under you before a fall that would nearly kill you",
                                WindClutch::isEnabled, WindClutch::toggleEnabled, List.of()),
                        new Module("Flight", "Fly like in creative; servers that don't allow flying kick you after a few seconds",
                                Flight::isEnabled, Flight::toggleEnabled, List.of(
                                new Slider("Speed", Flight.SPEED))),
                        new Module("No Fall", "No fall damage: the server is told you're on the ground while you fall",
                                NoFall::isEnabled, NoFall::toggleEnabled, List.of(
                                new Toggle("Keep mace slams", NoFall::isKeepSlams, NoFall::toggleKeepSlams))),
                        new Module("MLG Water", "Places water under you before a hard landing",
                                MlgWater::isEnabled, MlgWater::toggleEnabled, List.of(
                                new Choice("Min damage", MlgWater::minDamageLabel, MlgWater::cycleMinDamage),
                                new Toggle("Pick up water", MlgWater::isPickUp, MlgWater::togglePickUp))),
                        new Module("Web Escape", "Gets you out of cobwebs and fire with water",
                                WebEscape::isEnabled, WebEscape::toggleEnabled, List.of(
                                new Toggle("On fire too", WebEscape::isOnFire, WebEscape::toggleOnFire),
                                new Toggle("Pick up water", WebEscape::isPickUp, WebEscape::togglePickUp))),
                        new Module("Auto Web", "Webs the player you're looking at, on one key",
                                AutoWeb::isEnabled, AutoWeb::toggleEnabled, List.of(
                                new Bind("Key", () -> bindLabel(AutoWeb.keyCode(), AutoWeb.mouseButton()),
                                        AutoWeb::isAwaitingBinding, AutoWeb::awaitBinding),
                                new Toggle("Drain with lava", AutoWeb::isDrain, AutoWeb::toggleDrain))))),
                new Category("Utility", "T", 0xFF00E676, List.of(
                        new Module("Calibration", "Checks your ping when you join and hides Cart and Mace if it's bad",
                                Calibration::isEnabled, Calibration::toggleEnabled, List.of(
                                new Slider("Max ping", Calibration.MAX_PING),
                                new Toggle("Show all", Calibration::isShowAll, Calibration::toggleShowAll),
                                new Action(() -> "Run again", Calibration::runAgain))),
                        new Module("Keyboard Mode", "Keys the modules press go through your real keyboard",
                                Mc::isKeyboardMode, Mc::toggleKeyboardMode, List.of()),
                        new Module("Fast Use", "Hold right click to use blocks and items as fast as you can click",
                                FastUse::isEnabled, FastUse::toggleEnabled, List.of(
                                new Slider("CPS", FastUse.CPS))),
                        new Module("Auto Tool", "Picks the fastest tool while you mine",
                                AutoTool::isEnabled, AutoTool::toggleEnabled, List.of(
                                new Toggle("Swap back", AutoTool::isSwapBack, AutoTool::toggleSwapBack))),
                        new Module("Auto Sprint", "Sprints whenever you walk forward",
                                Utilities::isAutoSprint, Utilities::toggleAutoSprint, List.of()),
                        new Module("Auto Walk", "Walks forward for you",
                                Utilities::isAutoWalk, Utilities::toggleAutoWalk, List.of()),
                        new Module("Auto Eat", "Eats when you get hungry",
                                AutoEat::isEnabled, AutoEat::toggleEnabled, List.of(
                                new Choice("Hunger", AutoEat::hungerLabel, AutoEat::cycleHunger))),
                        new Module("Auto Fish", "Reels in on a bite and casts again",
                                AutoFish::isEnabled, AutoFish::toggleEnabled, List.of()),
                        new Module("Fullbright", "Lights up caves and nights",
                                Utilities::isFullbright, Utilities::toggleFullbright, List.of()),
                        new Module("Zoom", "Hold a key to zoom in",
                                Utilities::isZoom, Utilities::toggleZoom, List.of(
                                new Bind("Hold", () -> bindLabel(Utilities.zoomKey(), Utilities.zoomMouse()),
                                        Utilities::isAwaitingZoomBinding, Utilities::awaitZoomBinding),
                                new Choice("Zoom", () -> Utilities.zoomFactor() + "x", Utilities::cycleZoomFactor),
                                new Choice("Zoom in", Utilities::zoomStyleLabel, Utilities::cycleZoomStyle))),
                        new Module("Weather", "Turns off rain, or gives a film look",
                                Weather::isEnabled, Weather::toggleEnabled, List.of(
                                new Choice("Mode", Weather::modeLabel, Weather::cycleMode),
                                new Toggle("Film bars", Weather::isBars, Weather::toggleBars))),
                        new Module("Block Search", "Boxes the blocks you pick in loaded chunks, seen through walls",
                                BlockSearch::isEnabled, BlockSearch::toggleEnabled, List.of(
                                new Action(BlockSearch::label, () -> Mc.setScreen(minecraft, new BlockSearchScreen())),
                                new Action(() -> "Add the block I'm looking at", () -> BlockSearch.addLookedAt(minecraft)),
                                new Choice("Color", BlockSearch::colorLabel, BlockSearch::cycleColor),
                                new Slider("Fill", BlockSearch.FILL),
                                new Slider("Edge thickness", BlockSearch.EDGE),
                                new Toggle("Pulse", BlockSearch::isPulse, BlockSearch::togglePulse),
                                new Toggle("Green when covered in wool", BlockSearch::isWoolGreen, BlockSearch::toggleWoolGreen))),
                        new Module("Macros", "Your own key macros: walk, look, chat and commands (config/uranium-macros.txt)",
                                Macros::isEnabled, Macros::toggleEnabled, List.of(
                                new Action(Macros::label, () -> Macros.openFile(minecraft)),
                                new Action(() -> "Reload the file", () -> Macros.reloadIfChanged(minecraft, true)),
                                new Action(() -> "Stop the running macro", () -> Macros.stop(minecraft)))),
                        new Module("World Atlas", "A heatmap of where you've been and where players showed up",
                                WorldAtlas::isEnabled, WorldAtlas::toggleEnabled, List.of(
                                new Action(WorldAtlas::label, () -> Mc.setScreen(minecraft, new AtlasScreen())),
                                new Toggle("Record players seen", WorldAtlas::isTrackPlayers, WorldAtlas::toggleTrackPlayers))),
                        new Module("Entity Search", "Boxes the mobs you pick, seen through walls, with how far they are",
                                EntitySearch::isEnabled, EntitySearch::toggleEnabled, List.of(
                                new Action(EntitySearch::label, () -> Mc.setScreen(minecraft, new BlockSearchScreen(
                                        "Entity Search", "mob", "warden, creeper, enderman", EntitySearch::query,
                                        EntitySearch::setQuery, text -> EntitySearch.parse(text).size()))),
                                new Choice("Color", EntitySearch::colorLabel, EntitySearch::cycleColor),
                                new Slider("Fill", EntitySearch.FILL),
                                new Slider("Edge thickness", EntitySearch.EDGE),
                                new Toggle("Pulse", EntitySearch::isPulse, EntitySearch::togglePulse),
                                new Toggle("Name and distance", EntitySearch::isLabels, EntitySearch::toggleLabels))),
                        new Module("No Debuffs", "Removes blindness, nausea and darkness from your screen",
                                NoDebuffs::isEnabled, NoDebuffs::toggleEnabled, List.of(
                                new Toggle("Blindness", NoDebuffs::isBlindness, NoDebuffs::toggleBlindness),
                                new Toggle("Nausea", NoDebuffs::isNausea, NoDebuffs::toggleNausea),
                                new Toggle("Darkness", NoDebuffs::isDarkness, NoDebuffs::toggleDarkness),
                                new Toggle("Steady FOV", NoDebuffs::isSteadyFov, NoDebuffs::toggleSteadyFov))),
                        new Module("Free Cam", "Fly your view around while your body stands still",
                                FreeCam::isEnabled, FreeCam::toggleEnabled, List.of(
                                new Bind("Key", () -> FreeCam.isAwaitingBinding() ? "Press a key..."
                                        : bindLabel(FreeCam.keyCode(), FreeCam.mouseButton()),
                                        FreeCam::isAwaitingBinding, FreeCam::awaitBinding),
                                new Slider("Speed", FreeCam.SPEED))),
                        new Module("Auto Respawn", "Skips the death screen",
                                Utilities::isAutoRespawn, Utilities::toggleAutoRespawn, List.of(
                                new Toggle("Death coords", Utilities::isDeathCoords, Utilities::toggleDeathCoords))),
                        new Module("Hit Sound", "A ding when your hit lands",
                                Utilities::isHitSound, Utilities::toggleHitSound, List.of()),
                        new Module("Middle Click Friend", "Middle click a player to friend them",
                                Utilities::isMiddleClickFriend, Utilities::toggleMiddleClickFriend, List.of()),
                        new Module("Debug", "Shows what the modules do and what could get you flagged",
                                Debug::isEnabled, Debug::toggleEnabled, List.of(
                                new Action(() -> "Open the debug screen", () -> Mc.setScreen(minecraft, new DebugScreen())),
                                new Action(AimRecorder::label, AimRecorder::toggle))))),
                new Category("SkyBlock", "B", 0xFF00E5FF, skyBlock(minecraft)),
                new Category("Hunt", "N", 0xFFFF7A3D, List.of(
                        new Module("Base Finder", "Rates every chunk for signs of players and alerts on stashes",
                                BaseFinder::isEnabled, BaseFinder::toggleEnabled, List.of(
                                new Action(BaseFinder::label, () -> BaseFinder.openLog(minecraft)),
                                new Slider("Stash size", BaseFinder.STASH_SIZE),
                                new Slider("Log from score", BaseFinder.MIN_SCORE),
                                new Toggle("Chat alerts", BaseFinder::isAlerts, BaseFinder::toggleAlerts),
                                new Toggle("Labels in the world", BaseFinder::isLabels, BaseFinder::toggleLabels),
                                new Toggle("Look for tunnels", BaseFinder::isTunnels, BaseFinder::toggleTunnels))),
                        new Module("Chunk Trails", "Shows land others loaded before you, and older-version land",
                                ChunkTrails::isEnabled, ChunkTrails::toggleEnabled, List.of(
                                new Action(ChunkTrails::label, () -> Mc.setScreen(minecraft, new AtlasScreen())),
                                new Choice("Show", ChunkTrails::showLabel, ChunkTrails::cycleShow),
                                new Toggle("New chunks too", ChunkTrails::isShowNew, ChunkTrails::toggleShowNew),
                                new Toggle("Follow trail", ChunkTrails::isFollow, ChunkTrails::toggleFollow))),
                        new Module("Highway Helper", "Keeps you in your highway lane and warns about gaps ahead",
                                HighwayHelper::isEnabled, HighwayHelper::toggleEnabled, List.of(
                                new Action(HighwayHelper::label, () -> { }),
                                new Toggle("Lock to lane", HighwayHelper::isLock, HighwayHelper::toggleLock),
                                new Toggle("Gap ahead", HighwayHelper::isGapWarn, HighwayHelper::toggleGapWarn),
                                new Toggle("Side tunnels", HighwayHelper::isBranches, HighwayHelper::toggleBranches),
                                new Toggle("Nether roof holes", HighwayHelper::isRoofHoles, HighwayHelper::toggleRoofHoles))),
                        new Module("Base Guard", "Alarm when a stranger enters your base; can log you out",
                                BaseGuard::isEnabled, BaseGuard::toggleEnabled, List.of(
                                new Action(BaseGuard::baseLabel, () -> BaseGuard.setBaseHere(minecraft)),
                                new Action(() -> "Clear base", () -> BaseGuard.clearBase(minecraft)),
                                new Slider("Base radius", BaseGuard.RADIUS),
                                new Toggle("Alarm", BaseGuard::isAlarm, BaseGuard::toggleAlarm),
                                new Toggle("Log out on stranger", BaseGuard::isGuard, BaseGuard::toggleGuard),
                                new Shown(BaseGuard::isGuard, new Slider("  Log out range", BaseGuard.GUARD_RANGE)))),
                        new Module("Auto Reconnect", "Joins the server again after a kick or a drop",
                                AutoReconnect::isEnabled, AutoReconnect::toggleEnabled, List.of()),
                        new Module("Archive", "Remembers signs, books and what's in every container you open",
                                Archive::isEnabled, Archive::toggleEnabled, List.of(
                                new Action(Archive::label, () -> Mc.setScreen(minecraft, new ArchiveScreen())))))),
                new Category("HUD", "D", 0xFF64DD17, List.of(
                        new Module("Custom HUD", "Your own HUD in Starscript, from config/uranium-hud.txt",
                                CustomHud::isEnabled, CustomHud::toggleEnabled, List.of(
                                new Action(() -> "Open the HUD file", () -> CustomHud.openFile(minecraft)),
                                new Action(() -> "List variables", () -> CustomHud.listVariables(minecraft)),
                                new Action(() -> "Reload now", () -> CustomHud.reloadIfChanged(minecraft, true)))),
                        new Module("Speedometer", hud ? "A speed ring above your hotbar" : "Needs Fabric API's HUD module",
                                UraniumHud::isSpeedHudOn, UraniumHud::toggleSpeedHud, List.of(
                                new Choice("Position", UraniumHud::positionLabel, UraniumHud::togglePosition),
                                new Toggle("Warnings", UraniumHud::isWarningsOn, UraniumHud::toggleWarnings),
                                toggleKey(UraniumHud.TOGGLE_SPEED))),
                        new Module("Radar", hud ? "Shows nearby players around your crosshair" : "Needs Fabric API's HUD module",
                                UraniumHud::isRadarOn, UraniumHud::toggleRadar, List.of(
                                new Choice("Range", () -> UraniumHud.radarRange() + " m", UraniumHud::cycleRadarRange),
                                new Choice("Team", () -> UraniumHud.isIgnoreTeam() ? "Ignore" : "Show",
                                        UraniumHud::toggleIgnoreTeam),
                                new Action(() -> friendLabel(minecraft), () -> toggleFriend(minecraft)),
                                toggleKey(UraniumHud.TOGGLE_RADAR))),
                        new Module("Slam Meter", "Shows how hard your mace slam will hit, and KILL or POP",
                                SlamMeter::isEnabled, SlamMeter::toggleEnabled, List.of()),
                        new Module("Combat Alerts", "Shows when a player eats, pops a totem or loses their shield",
                                CombatAlerts::isEnabled, CombatAlerts::toggleEnabled, List.of(
                                new Toggle("Sound", CombatAlerts::isSound, CombatAlerts::toggleSound))),
                        new Module("Minimal HUD", hud ? "A quiet HUD that fades away outside of fights"
                                : "Needs Fabric API's HUD module",
                                MinimalHud::isEnabled, MinimalHud::toggleEnabled, List.of()),
                        new Module("Armor HUD", hud ? "Shows your armor next to the hotbar and warns when something runs low"
                                : "Needs Fabric API's HUD module",
                                ArmorHud::isEnabled, ArmorHud::toggleEnabled, List.of(
                                new Toggle("Alerts", ArmorHud::isAlerts, ArmorHud::toggleAlerts))),
                        new Module("Pop Chams", hud ? "A ghost where a player pops a totem, with their name and count"
                                : "Needs Fabric API's rendering module",
                                PopChams::isEnabled, PopChams::toggleEnabled, List.of()),
                        new Module("Damage Particles", hud ? "Old-school red -1s fly off players you hit"
                                : "Needs Fabric API's rendering module",
                                DamageParticles::isEnabled, DamageParticles::toggleEnabled, List.of()),
                        new Module("Hit Wheels", hud ? "A wheel over players' heads that turns each time they get hit"
                                : "Needs Fabric API's rendering module",
                                HitWheels::isEnabled, HitWheels::toggleEnabled, List.of(
                                new Choice("Spin", HitWheels::spinLabel, HitWheels::cycleSpin),
                                new Choice("Who", HitWheels::whoLabel, HitWheels::cycleWho),
                                new Choice("Helmet", HitWheels::helmetLabel, HitWheels::cycleHelmet))),
                        new Module("Health Tags", hud ? "A health bar over players' heads: green you're ahead, red they are"
                                : "Needs Fabric API's rendering module",
                                HealthTags::isEnabled, HealthTags::toggleEnabled, List.of(
                                new Choice("Who", HealthTags::whoLabel, HealthTags::cycleWho))),
                        new Module("Vanilla HUD", "Hides everything but the normal game HUD",
                                HudFilter::isHideAll, HudFilter::toggleHideAll, List.of(
                                toggleKey(UraniumHud.TOGGLE_HIDE))),
                        new Module("Hide Other Clients", "Hides the module lists other clients draw",
                                HudFilter::isEnabled, HudFilter::toggleEnabled, hideRows()),
                        new Module("Fall Damage", hud ? "Shows the fall damage you'll take before you land" : "Needs Fabric API's HUD module",
                                UraniumHud::isLandingOn, UraniumHud::toggleLanding, List.of(
                                toggleKey(UraniumHud.TOGGLE_LANDING))),
                        new Module("Combat Stats", hud ? "Shows your ping, shield timing and shield breaks"
                                : "Needs Fabric API's HUD module",
                                CombatStats::isOn, CombatStats::toggle, List.of()),
                        new Module("Combo Counter", "Shows your hits in a row",
                                PvpHud::isCombo, PvpHud::toggleCombo, List.of(
                                new Action(() -> "Reset best combo", PvpHud::resetBest))),
                        new Module("Pot Counter", "Shows how many pots, gapples and pearls you have left",
                                PvpHud::isPots, PvpHud::togglePots, List.of()),
                        new Module("Target HUD", "Shows the health and armor of the player you last hit",
                                PvpHud::isTarget, PvpHud::toggleTarget, List.of()))));
    }

    /** Hide other clients: a switch for each source seen drawing on the HUD (on = hidden). */
    private static List<Row> hideRows() {
        List<String> seen = HudFilter.seen();
        if (seen.isEmpty()) {
            return List.of(new Action(() -> HudFilter.isEnabled() ? "Nothing else has drawn yet"
                    : "Turn on, then sources show here", () -> {}));
        }
        java.util.ArrayList<Row> rows = new java.util.ArrayList<>();
        for (String source : seen) {
            String label = "Hide " + (source.length() > 30 ? source.substring(0, 29) + "\u2026" : source);
            rows.add(new Toggle(label, () -> HudFilter.isHidden(source), () -> HudFilter.toggleHidden(source)));
        }
        return rows;
    }

    /** A key that turns a HUD module on or off without opening the menu. */
    private static Bind toggleKey(int module) {
        return new Bind("Toggle key", () -> UraniumHud.awaitingToggle() == module ? "Press a key (Esc: none)"
                : bindLabel(UraniumHud.toggleKey(module), UraniumHud.toggleMouse(module)),
                () -> UraniumHud.awaitingToggle() == module, () -> UraniumHud.awaitToggleBinding(module));
    }

    /** The player you look at, else the nearest one; friends never set off the Radar. */
    private static String friendLabel(Minecraft minecraft) {
        Player candidate = UraniumHud.friendCandidate(minecraft);
        if (candidate == null) {
            return "Friends: " + UraniumHud.friendCount();
        }
        return (UraniumHud.isFriend(candidate) ? "Unfriend " : "Friend ") + candidate.getName().getString();
    }

    private static void toggleFriend(Minecraft minecraft) {
        Player candidate = UraniumHud.friendCandidate(minecraft);
        if (candidate != null) {
            UraniumHud.toggleFriend(candidate);
        }
    }

    /** A binding's name as the game shows it ("R", "Left Shift", "Mouse 4"), or "None". */
    static String bindLabel(int keyCode, int mouseButton) {
        if (mouseButton >= 0) {
            return InputLoop.mouseLabel(mouseButton);
        }
        if (keyCode < 0) {
            return "None";
        }
        return Mc.keyboard().getOrCreate(keyCode).getDisplayName().getString();
    }
}
