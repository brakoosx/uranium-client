package app;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;

/**
 * Saves the settings to .minecraft/config/uranium.properties after every
 * change and loads them when an injected version starts and whenever you change server, so
 * new versions and Unload keep your setup. The keys never change between versions.
 *
 * Per server: a server on the combat-off list keeps every module that acts for you (Spear
 * Dash, Auto Stun, Mace Swap, Auto Totem, Auto Weapon, Reach Swap, Quick Throw, Web Escape, Auto Web,
 * MLG Water, W-Tap, Jump Reset, Auto Gapple)
 * from firing there; the Utility modules work everywhere. A server with its own settings keeps its module settings under
 * "server.<address>." keys, and anywhere else uses the plain keys (your defaults). The HUD
 * layout, toggle keys, menu position and open tab are shared by every server.
 */
final class Settings {
    private static final String FILE_NAME = "uranium.properties";
    /** Where settings lived before the rename; copied over once, and left in place. */
    private static final String OLD_FILE_NAME = "spear-injector.properties";
    private static final String SERVER_PREFIX = "server.";
    // Server addresses; read and changed on the render thread only.
    private static final Set<String> COMBAT_OFF = new TreeSet<>();
    private static final Set<String> OWN_SETTINGS = new TreeSet<>();
    private static String loadedFor = "";

    private Settings() {}

    static void load(Minecraft minecraft) {
        Properties file = read(minecraft);
        String server = currentServer(minecraft);
        loadedFor = server;
        COMBAT_OFF.clear();
        COMBAT_OFF.addAll(list(file, "servers.combatOff"));
        OWN_SETTINGS.clear();
        OWN_SETTINGS.addAll(list(file, "servers.ownSettings"));
        loadShared(file);
        loadModules(file, OWN_SETTINGS.contains(server) ? SERVER_PREFIX + server + "." : "");
    }

    /** Called from the input loop: switches to the right settings when you change server. */
    static void followServer(Minecraft minecraft) {
        if (!currentServer(minecraft).equals(loadedFor)) {
            load(minecraft);
        }
    }

    static void save(Minecraft minecraft) {
        // Start from the file so other servers' settings are kept.
        Properties file = read(minecraft);
        String server = currentServer(minecraft);
        file.setProperty("servers.combatOff", String.join(",", COMBAT_OFF));
        file.setProperty("servers.ownSettings", String.join(",", OWN_SETTINGS));
        saveShared(file);
        saveModules(file, OWN_SETTINGS.contains(server) ? SERVER_PREFIX + server + "." : "");
        Path path = file(minecraft);
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                file.store(writer, "SPEAR settings, shared by every injected version");
            }
        } catch (IOException ignored) {
            // Settings just are not kept this time.
        }
    }

    private static void loadShared(Properties file) {
        // New keys for the Uranium window, so it starts centred rather than where the old panel was.
        ClickGuiScreen.setPosition(
                integer(file, "gui.window.x", ClickGuiScreen.panelX()),
                integer(file, "gui.window.y", ClickGuiScreen.panelY()));
        ClickGuiScreen.setTab(integer(file, "gui.tab", ClickGuiScreen.tab()));
        ClickGuiScreen.setLayout(file.getProperty("gui.windows", ""));
        ModuleBinds.load(file);
        HandProfile.load(file);
        Debug.setEnabled(Boolean.parseBoolean(file.getProperty("debug.enabled", String.valueOf(Debug.isEnabled()))));
        for (int element = 0; element < UraniumHud.ELEMENTS; element++) {
            String key = "hud.offset." + UraniumHud.elementKey(element);
            UraniumHud.setOffset(element,
                    integer(file, key + ".x", UraniumHud.offsetX(element)),
                    integer(file, key + ".y", UraniumHud.offsetY(element)));
        }
        for (int module = 0; module < UraniumHud.TOGGLES; module++) {
            String key = "hud.toggle." + UraniumHud.toggleKeyName(module);
            UraniumHud.setToggleBinding(module,
                    integer(file, key + ".key", UraniumHud.toggleKey(module)),
                    integer(file, key + ".mouse", UraniumHud.toggleMouse(module)));
        }
    }

    private static void saveShared(Properties file) {
        file.setProperty("gui.window.x", String.valueOf(ClickGuiScreen.panelX()));
        file.setProperty("gui.window.y", String.valueOf(ClickGuiScreen.panelY()));
        file.setProperty("gui.tab", String.valueOf(ClickGuiScreen.tab()));
        file.setProperty("gui.windows", ClickGuiScreen.layout());
        ModuleBinds.save(file);
        HandProfile.save(file);
        file.setProperty("debug.enabled", String.valueOf(Debug.isEnabled()));
        for (int element = 0; element < UraniumHud.ELEMENTS; element++) {
            String key = "hud.offset." + UraniumHud.elementKey(element);
            file.setProperty(key + ".x", String.valueOf(UraniumHud.offsetX(element)));
            file.setProperty(key + ".y", String.valueOf(UraniumHud.offsetY(element)));
        }
        for (int module = 0; module < UraniumHud.TOGGLES; module++) {
            String key = "hud.toggle." + UraniumHud.toggleKeyName(module);
            file.setProperty(key + ".key", String.valueOf(UraniumHud.toggleKey(module)));
            file.setProperty(key + ".mouse", String.valueOf(UraniumHud.toggleMouse(module)));
        }
    }

    /** Module settings: under the prefix if there, else the plain key, else unchanged. */
    private static void loadModules(Properties file, String prefix) {
        Profile p = new Profile(file, prefix);
        SpearDash.setEnabled(p.bool("dash.enabled", false));
        SpearDash.setBinding(p.integer("dash.key", SpearDash.keyCode()),
                p.integer("dash.mouse", SpearDash.mouseButton()));
        SpearDash.setDashCount(p.integer("dash.count", SpearDash.dashCount()));
        // Older saves had one fixed return delay.
        int oldReturn = p.integer("dash.returnDelayMs", -1);
        if (oldReturn >= 0) {
            p.num("dash.return", SpearDash.RETURN, oldReturn, oldReturn);
        } else {
            p.num("dash.return", SpearDash.RETURN);
        }
        p.num("dash.swapDelay", SpearDash.SWAP_DELAY);
        p.num("dash.jabDelay", SpearDash.JAB_DELAY);
        p.num("dash.chainGap", SpearDash.CHAIN_GAP);
        SpearDash.setFlatMode(p.integer("dash.flatMode", SpearDash.flatMode()));
        SpearDash.setReadySound(p.bool("dash.readySound", SpearDash.isReadySound()));
        SpearDash.setFromSlot(p.integer("dash.fromSlot", SpearDash.fromSlot()));
        AutoStun.setEnabled(p.bool("shield.enabled", AutoStun.isEnabled()));
        AutoStun.setBinding(p.integer("shield.key", AutoStun.keyCode()),
                p.integer("shield.mouse", AutoStun.mouseButton()));
        AutoStun.setAxeHits(p.integer("shield.hits", AutoStun.axeHits()));
        AutoStun.setOnAttackClick(p.bool("shield.onClick", AutoStun.isOnAttackClick()));
        AutoStun.setAnyAttack(p.bool("shield.anyAttack", AutoStun.isAnyAttack()));
        AutoStun.setTiming(p.integer("shield.timing", AutoStun.timing()));
        DragClick.setEnabled(p.bool("dragClick.enabled", DragClick.isEnabled()));
        DragClick.setButtons(p.integer("dragClick.buttons", DragClick.buttons()));
        p.num("dragClick.cps", DragClick.CPS);
        FastUse.setEnabled(p.bool("fastUse.enabled", FastUse.isEnabled()));
        p.num("fastUse.cps", FastUse.CPS);
        SkyBlockChat.setEnabled(p.bool("skyblockChat.enabled", SkyBlockChat.isEnabled()));
        SkyBlockMode.setEnabled(p.bool("skyblockMode.enabled", SkyBlockMode.isEnabled()));
        p.num("skyblockMode.panelSize", SkyBlockMode.PANEL_SIZE);
        SkyBlockMode.setPanel(p.integer("skyblockMode.panelX", SkyBlockMode.panelX()),
                p.integer("skyblockMode.panelY", SkyBlockMode.panelY()));
        SkyBlockMode.setFolded(p.bool("skyblockMode.folded", SkyBlockMode.isFolded()));
        p.num("skyblockMode.panelWidth", SkyBlockMode.PANEL_WIDTH);
        SkyMarket.setPriceBox(p.bool("skyblockMode.priceBox", SkyMarket.isPriceBox()));
        SkyMarket.setChestProfit(p.bool("skyblockMode.chestProfit", SkyMarket.isChestProfit()));
        SkyMarket.setChart(p.bool("skyblockMode.chart", SkyMarket.isChart()));
        for (int i = 0; i < SkyMarket.TOOLS.length; i++) {
            SkyMarket.TOOL_ON[i] = p.bool("skyblockMode." + SkyMarket.TOOLS[i][0], SkyMarket.TOOL_ON[i]);
        }
        RouteRecorder.setEnabled(p.bool("routes.enabled", RouteRecorder.isEnabled()));
        CropBreaker.setEnabled(p.bool("cropBreaker.enabled", CropBreaker.isEnabled()));
        RouteRecorder.setMode(p.integer("routes.mode", RouteRecorder.mode()));
        RouteRecorder.setStorageRoute(p.bool("routes.storage", RouteRecorder.isStorageRoute()));
        p.num("routes.switchBelow", RouteRecorder.SWITCH_BELOW);
        for (SkyBlock.Feature feature : SkyBlock.features()) {
            feature.setEnabled(p.bool("sb." + feature.id() + ".enabled", feature.isEnabled()));
            for (var num : feature.nums().entrySet()) {
                p.num("sb." + feature.id() + "." + num.getKey(), num.getValue());
            }
        }
        AutoStun.setMaceFollowUp(p.bool("shield.mace", AutoStun.isMaceFollowUp()));
        p.num("shield.chance", AutoStun.CHANCE);
        p.num("shield.swapDelay", AutoStun.SWAP_DELAY);
        p.num("shield.hitDelay", AutoStun.HIT_DELAY);
        p.num("shield.betweenHits", AutoStun.BETWEEN_HITS);
        p.num("shield.axeToMace", AutoStun.AXE_TO_MACE);
        p.num("shield.swapBack", AutoStun.SWAP_BACK);
        MaceSwap.setEnabled(p.bool("maceSwap.enabled", MaceSwap.isEnabled()));
        MaceSwap.setPreswap(p.bool("maceSwap.preswap", MaceSwap.isPreswap()));
        MaceSwap.setSwapBack(p.bool("maceSwap.swapBack", MaceSwap.isSwapBack()));
        p.num("maceSwap.preswapRange", MaceSwap.PRESWAP_RANGE);
        MaceSwap.setGroundBreach(p.bool("maceSwap.groundBreach", MaceSwap.isGroundBreach()));
        p.num("maceSwap.breachArmor", MaceSwap.BREACH_ARMOR);
        ElytraMace.setEnabled(p.bool("elytraMace.enabled", ElytraMace.isEnabled()));
        ElytraMace.setGlideAgain(p.bool("elytraMace.glideAgain", ElytraMace.isGlideAgain()));
        WebEscape.setEnabled(p.bool("webEscape.enabled", WebEscape.isEnabled()));
        WebEscape.setPickUp(p.bool("webEscape.pickUp", WebEscape.isPickUp()));
        WebEscape.setOnFire(p.bool("webEscape.onFire", WebEscape.isOnFire()));
        AutoWeb.setEnabled(p.bool("webTrap.enabled", AutoWeb.isEnabled()));
        AutoWeb.setBinding(p.integer("webTrap.key", AutoWeb.keyCode()),
                p.integer("webTrap.mouse", AutoWeb.mouseButton()));
        AutoWeb.setDrain(p.bool("webTrap.drain", AutoWeb.isDrain()));
        MlgWater.setEnabled(p.bool("mlg.enabled", MlgWater.isEnabled()));
        WindClutch.setEnabled(p.bool("windClutch.enabled", WindClutch.isEnabled()));
        AutoTotem.setEnabled(p.bool("autoTotem.enabled", AutoTotem.isEnabled()));
        AutoTotem.setMode(p.integer("autoTotem.mode", AutoTotem.mode()));
        p.num("autoTotem.reaction", AutoTotem.REACTION);
        p.num("autoTotem.stepDelay", AutoTotem.STEP_DELAY);
        AutoWeapon.setEnabled(p.bool("autoWeapon.enabled", AutoWeapon.isEnabled()));
        AutoWeapon.setAnyAttack(p.bool("autoWeapon.anyAttack", AutoWeapon.isAnyAttack()));
        p.num("autoWeapon.chance", AutoWeapon.CHANCE);
        ReachSwap.setEnabled(p.bool("reachSwap.enabled", ReachSwap.isEnabled()));
        ReachSwap.setMode(p.integer("reachSwap.mode", ReachSwap.mode()));
        p.num("reachSwap.switchBack", ReachSwap.SWITCH_BACK);
        p.num("autoWeapon.swapDelay", AutoWeapon.SWAP_DELAY);
        p.num("autoWeapon.hitDelay", AutoWeapon.HIT_DELAY);
        AutoGapple.setEnabled(p.bool("autoGapple.enabled", AutoGapple.isEnabled()));
        AutoGapple.setHealthIndex(p.integer("autoGapple.health", AutoGapple.healthIndex()));
        AutoTool.setEnabled(p.bool("autoTool.enabled", AutoTool.isEnabled()));
        AutoTool.setSwapBack(p.bool("autoTool.swapBack", AutoTool.isSwapBack()));
        Utilities.setAutoSprint(p.bool("util.autoSprint", Utilities.isAutoSprint()));
        Utilities.setFullbright(p.bool("util.fullbright", Utilities.isFullbright()));
        Utilities.setZoom(p.bool("util.zoom", Utilities.isZoom()));
        Utilities.setZoomSmooth(p.bool("util.zoomSmooth", Utilities.isZoomSmooth()));
        Utilities.setZoomFactor(p.integer("util.zoomFactor", Utilities.zoomFactor()));
        Utilities.setZoomBinding(p.integer("util.zoomKey", Utilities.zoomKey()),
                p.integer("util.zoomMouse", Utilities.zoomMouse()));
        Utilities.setAutoRespawn(p.bool("util.autoRespawn", Utilities.isAutoRespawn()));
        Utilities.setDeathCoords(p.bool("util.deathCoords", Utilities.isDeathCoords()));
        Utilities.setAutoWalk(p.bool("util.autoWalk", Utilities.isAutoWalk()));
        // On/off keeps its old Clear Weather key, so it carries over.
        Weather.setEnabled(p.bool("util.clearWeather", Weather.isEnabled()));
        Weather.setMode(p.string("util.weatherMode", Weather.modeLabel()));
        Weather.setBars(p.bool("util.weatherBars", Weather.isBars()));
        Macros.setEnabled(p.bool("macros.enabled", Macros.isEnabled()));
        WorldAtlas.setEnabled(p.bool("atlas.enabled", WorldAtlas.isEnabled()));
        BaseFinder.setEnabled(p.bool("baseFinder.enabled", BaseFinder.isEnabled()));
        BaseFinder.setAlerts(p.bool("baseFinder.alerts", BaseFinder.isAlerts()));
        BaseFinder.setLabels(p.bool("baseFinder.labels", BaseFinder.isLabels()));
        BaseFinder.setTunnels(p.bool("baseFinder.tunnels", BaseFinder.isTunnels()));
        p.num("baseFinder.stashSize", BaseFinder.STASH_SIZE);
        p.num("baseFinder.minScore", BaseFinder.MIN_SCORE);
        ChunkTrails.setEnabled(p.bool("trails.enabled", ChunkTrails.isEnabled()));
        ChunkTrails.setShow(p.string("trails.show", ChunkTrails.showLabel()));
        ChunkTrails.setShowNew(p.bool("trails.showNew", ChunkTrails.isShowNew()));
        HighwayHelper.setEnabled(p.bool("highway.enabled", HighwayHelper.isEnabled()));
        HighwayHelper.setLock(p.bool("highway.lock", HighwayHelper.isLock()));
        HighwayHelper.setGapWarn(p.bool("highway.gap", HighwayHelper.isGapWarn()));
        HighwayHelper.setBranches(p.bool("highway.branches", HighwayHelper.isBranches()));
        HighwayHelper.setRoofHoles(p.bool("highway.roofHoles", HighwayHelper.isRoofHoles()));
        BaseGuard.setEnabled(p.bool("baseGuard.enabled", BaseGuard.isEnabled()));
        BaseGuard.setAlarm(p.bool("baseGuard.alarm", BaseGuard.isAlarm()));
        BaseGuard.setGuard(p.bool("baseGuard.guard", BaseGuard.isGuard()));
        BaseGuard.setBase(p.string("baseGuard.base", BaseGuard.base()));
        p.num("baseGuard.radius", BaseGuard.RADIUS);
        p.num("baseGuard.guardRange", BaseGuard.GUARD_RANGE);
        AutoReconnect.setEnabled(p.bool("autoReconnect.enabled", AutoReconnect.isEnabled()));
        Archive.setEnabled(p.bool("archive.enabled", Archive.isEnabled()));
        NoFall.setEnabled(p.bool("noFall.enabled", NoFall.isEnabled()));
        AnchorCrystal.setEnabled(p.bool("anchorCrystal.enabled", AnchorCrystal.isEnabled()));
        SpearMace.setEnabled(p.bool("spearMace.enabled", SpearMace.isEnabled()));
        Reach.setEnabled(p.bool("reach.enabled", Reach.isEnabled()));
        AimLock.setEnabled(p.bool("aimLock.enabled", AimLock.isEnabled()));
        AimLock.setAnyItem(p.bool("aimLock.anyItem", AimLock.isAnyItem()));
        p.num("aimLock.nudgeSpeed", AimLock.NUDGE_SPEED);
        p.num("aimLock.nudgeAngle", AimLock.NUDGE_ANGLE);
        p.num("aimLock.range", AimLock.RANGE);
        p.num("aimLock.longest", AimLock.LONGEST);
        p.num("aimLock.freeAfter", AimLock.FREE_AFTER);
        AutoBow.setEnabled(p.bool("autoBow.enabled", AutoBow.isEnabled()));
        AutoBow.setMobs(p.bool("autoBow.mobs", AutoBow.isMobs()));
        p.num("autoBow.sensitivity", AutoBow.SENSITIVITY);
        Reach.setBlocks(p.bool("reach.blocks", Reach.isBlocks()));
        p.num("reach.entity", Reach.ENTITY);
        SpearMace.setWaitProtection(p.bool("spearMace.wait", SpearMace.isWaitProtection()));
        AnchorCrystal.setAnchor(p.bool("anchorCrystal.anchor", AnchorCrystal.isAnchor()));
        AnchorCrystal.setMacro(p.bool("anchorCrystal.macro", AnchorCrystal.isMacro()));
        AnchorCrystal.setCrystal(p.bool("anchorCrystal.crystal", AnchorCrystal.isCrystal()));
        p.num("anchorCrystal.speed", AnchorCrystal.SPEED);
        p.num("flight.speed", Flight.SPEED);
        NoFall.setKeepSlams(p.bool("noFall.keepSlams", NoFall.isKeepSlams()));
        ElytraSwap.setReplace(p.bool("chestSwap.replace", ElytraSwap.isReplace()));
        p.num("chestSwap.replaceAt", ElytraSwap.REPLACE_AT);
        WorldAtlas.setTrackPlayers(p.bool("atlas.players", WorldAtlas.isTrackPlayers()));
        CustomHud.setEnabled(p.bool("customHud.enabled", CustomHud.isEnabled()));
        EntitySearch.setEnabled(p.bool("entitySearch.enabled", EntitySearch.isEnabled()));
        EntitySearch.setQuery(p.string("entitySearch.mobs", EntitySearch.query()));
        EntitySearch.setColor(p.string("entitySearch.color", EntitySearch.colorLabel()));
        EntitySearch.setPulse(p.bool("entitySearch.pulse", EntitySearch.isPulse()));
        EntitySearch.setLabels(p.bool("entitySearch.labels", EntitySearch.isLabels()));
        p.num("entitySearch.fill", EntitySearch.FILL);
        p.num("entitySearch.edge", EntitySearch.EDGE);
        NoDebuffs.setEnabled(p.bool("noDebuffs.enabled", NoDebuffs.isEnabled()));
        NoDebuffs.setBlindness(p.bool("noDebuffs.blindness", NoDebuffs.isBlindness()));
        NoDebuffs.setNausea(p.bool("noDebuffs.nausea", NoDebuffs.isNausea()));
        NoDebuffs.setDarkness(p.bool("noDebuffs.darkness", NoDebuffs.isDarkness()));
        NoDebuffs.setSteadyFov(p.bool("noDebuffs.steadyFov", NoDebuffs.isSteadyFov()));
        FreeCam.setBinding(p.integer("freeCam.key", FreeCam.keyCode()), p.integer("freeCam.mouse", FreeCam.mouseButton()));
        p.num("freeCam.speed", FreeCam.SPEED);
        BlockSearch.setEnabled(p.bool("blockSearch.enabled", BlockSearch.isEnabled()));
        BlockSearch.setQuery(p.string("blockSearch.blocks", BlockSearch.query()));
        BlockSearch.setColor(p.string("blockSearch.color", BlockSearch.colorLabel()));
        BlockSearch.setPulse(p.bool("blockSearch.pulse", BlockSearch.isPulse()));
        BlockSearch.setWoolGreen(p.bool("blockSearch.woolGreen", BlockSearch.isWoolGreen()));
        p.num("blockSearch.fill", BlockSearch.FILL);
        p.num("blockSearch.edge", BlockSearch.EDGE);
        Utilities.setHitSound(p.bool("util.hitSound", Utilities.isHitSound()));
        HudFilter.setHiddenSetting(p.string("util.hideOtherClients.sources", HudFilter.hiddenSetting()));
        HudFilter.setEnabled(p.bool("util.hideOtherClients", HudFilter.isEnabled()));
        Utilities.setMiddleClickFriend(p.bool("util.middleClickFriend", Utilities.isMiddleClickFriend()));
        QuickThrow.setEnabled(p.bool("quickThrow.enabled", QuickThrow.isEnabled()));
        QuickThrow.setItem(p.integer("quickThrow.item", QuickThrow.item()));
        QuickThrow.setBinding(p.integer("quickThrow.key", QuickThrow.keyCode()),
                p.integer("quickThrow.mouse", QuickThrow.mouseButton()));
        p.num("quickThrow.swapDelay", QuickThrow.SWAP_DELAY);
        p.num("quickThrow.throwDelay", QuickThrow.THROW_DELAY);
        p.num("quickThrow.swapBack", QuickThrow.SWAP_BACK);
        PearlCatch.setEnabled(p.bool("pearlCatch.enabled", PearlCatch.isEnabled()));
        PearlCatch.setOnRightClick(p.bool("pearlCatch.onRightClick", PearlCatch.isOnRightClick()));
        TriggerBot.setEnabled(p.bool("hit.enabled", TriggerBot.isEnabled()));
        p.num("hit.chance", TriggerBot.CHANCE);
        TriggerBot.setAuto(p.bool("hit.auto", TriggerBot.isAuto()));
        TriggerBot.setOffHoldingMask(p.integer("hit.offHolding", TriggerBot.offHoldingMask()));
        TriggerBot.setSignsMask(p.integer("hit.signs", TriggerBot.signsMask()));
        TriggerBot.setRandomDelay(p.bool("hit.randomDelay", TriggerBot.isRandomDelay()));
        TriggerBot.setCritWait(p.bool("hit.critWait", TriggerBot.isCritWait()));
        p.num("hit.delay", TriggerBot.DELAY);
        HitSelect.setEnabled(p.bool("slamSaver.enabled", HitSelect.isEnabled()));
        KnockbackDisplacement.setEnabled(p.bool("knockbackSteer.enabled", KnockbackDisplacement.isEnabled()));
        p.num("knockbackSteer.maxTurn", KnockbackDisplacement.MAX_TURN);
        KnockbackDisplacement.setMode(p.integer("knockbackSteer.mode", KnockbackDisplacement.mode()));
        SlamCombo.setEnabled(p.bool("slamFollowUp.enabled", SlamCombo.isEnabled()));
        TargetStrafe.setEnabled(p.bool("slamSteer.enabled", TargetStrafe.isEnabled()));
        SlamMeter.setEnabled(p.bool("slamMeter.enabled", SlamMeter.isEnabled()));
        CombatAlerts.setEnabled(p.bool("punishAlerts.enabled", CombatAlerts.isEnabled()));
        CombatAlerts.setSound(p.bool("punishAlerts.sound", CombatAlerts.isSound()));
        CrossbowCart.setEnabled(p.bool("cartHighTier.enabled", CrossbowCart.isEnabled()));
        BowCart.setEnabled(p.bool("cartLowTier.enabled", BowCart.isEnabled()));
        CrossbowCart.setShoot(p.bool("cartHighTier.shoot", CrossbowCart.isShoot()));
        p.num("cartHighTier.delay", CrossbowCart.DELAY);
        p.num("cartHighTier.chance", CrossbowCart.CHANCE);
        p.num("cartHighTier.guardUnder", CrossbowCart.GUARD_UNDER);
        p.num("cartLowTier.chance", BowCart.CHANCE);
        BowCart.setLowestDraw(p.bool("cartLowTier.lowestDraw", BowCart.isLowestDraw()));
        BowCart.setLook(p.integer("cartLowTier.look", BowCart.look()));
        ArmorHud.setEnabled(p.bool("armorSlots.enabled", ArmorHud.isEnabled()));
        AntiCart.setEnabled(p.bool("cartBlock.enabled", AntiCart.isEnabled()));
        p.num("cartBlock.range", AntiCart.RANGE);
        p.num("cartBlock.blocks", AntiCart.BLOCKS);
        AntiCart.setJumpBlock(p.bool("cartBlock.jumpBlock", AntiCart.isJumpBlock()));
        AntiCart.setAlert(p.bool("cartBlock.alert", AntiCart.isAlert()));
        AntiCart.setOnlySeen(p.bool("cartBlock.onlySeen", AntiCart.isOnlySeen()));
        p.num("cartBlock.reaction", AntiCart.REACTION);
        AntiCart.setSpiderSense(p.bool("cartBlock.spiderSense", AntiCart.isSpiderSense()));
        p.num("cartBlock.alertRange", AntiCart.ALERT_RANGE);
        ArmorHud.setAlerts(p.bool("armorSlots.alerts", ArmorHud.isAlerts()));
        BowCart.setCrossbowToo(p.bool("cartLowTier.crossbowToo", BowCart.isCrossbowToo()));
        p.num("cartLowTier.delay", BowCart.DELAY);
        CrossbowCart.setReplenish(p.bool("cartHighTier.replenish", CrossbowCart.isReplenish()));
        InvCrossbow.setEnabled(p.bool("cartHighTier.inventoryCrossbow", InvCrossbow.isEnabled()));
        Cart.setSpeedIndex(p.integer("cart.speed", Cart.speedIndex()));
        BowCart.setReplenish(p.bool("cartLowTier.replenish", BowCart.isReplenish()));
        PopChams.setEnabled(p.bool("popChams.enabled", PopChams.isEnabled()));
        MinimalHud.setEnabled(p.bool("twoAm.enabled", MinimalHud.isEnabled()));
        PlayStyle.setCracked(p.bool("playStyle.cracked", PlayStyle.isCracked()));
        CrossbowCart.setAutoReload(p.bool("cartHighTier.autoReload", CrossbowCart.isAutoReload()));
        CrossbowCart.setHardSwitch(p.bool("cartHighTier.hardSwitch", CrossbowCart.isHardSwitch()));
        CrossbowCart.setOverload(p.bool("cartHighTier.overload", CrossbowCart.isOverload()));
        CrossbowCart.setSmoothLook(p.bool("cartHighTier.smoothLook", CrossbowCart.isSmoothLook()));
        Cart.setMacro(p.bool("cart.macro", Cart.isMacro()));
        SelfBlast.setMode(p.integer("cart.selfGuard", SelfBlast.mode()));
        BowCart.setAutoReload(p.bool("cartLowTier.autoReload", BowCart.isAutoReload()));
        DamageParticles.setEnabled(p.bool("damageParticles.enabled", DamageParticles.isEnabled()));
        KillAura.setEnabled(p.bool("worldSlash.enabled", KillAura.isEnabled()));
        p.num("worldSlash.range", KillAura.RANGE);
        p.num("worldSlash.speed", KillAura.SPEED);
        p.num("worldSlash.fov", KillAura.FOV);
        p.num("worldSlash.reaction", KillAura.REACTION);
        p.num("worldSlash.chance", KillAura.CHANCE);
        KillAura.setMobs(p.bool("worldSlash.mobs", KillAura.isMobs()));
        KillAura.setMode(p.string("worldSlash.mode", KillAura.modeLabel()));
        KillAura.setStopAfter(p.string("worldSlash.stopAfter", KillAura.stopAfterLabel()));
        WeaponGlow.setEnabled(p.bool("worldSlash.glow", WeaponGlow.isEnabled()));
        p.num("worldSlash.wurstRange", WurstAura.RANGE);
        p.num("worldSlash.wurstSpeed", WurstAura.SPEED);
        p.num("worldSlash.wurstRandom", WurstAura.RANDOM_MS);
        p.num("worldSlash.wurstFov", WurstAura.FOV);
        WurstAura.setPriority(p.string("worldSlash.wurstPriority", WurstAura.priorityLabel()));
        WurstAura.setAim(p.string("worldSlash.wurstAim", WurstAura.aimLabel()));
        WurstAura.setSwing(p.string("worldSlash.wurstSwing", WurstAura.swingLabel()));
        WurstAura.setLineOfSight(p.bool("worldSlash.wurstLineOfSight", WurstAura.isLineOfSight()));
        WurstAura.setDamageIndicator(p.bool("worldSlash.wurstDamageIndicator", WurstAura.isDamageIndicator()));
        AimAssist.setEnabled(p.bool("aimHelper.enabled", AimAssist.isEnabled()));
        AimAssist.setDriftLock(p.bool("aimHelper.driftLock", AimAssist.isDriftLock()));
        p.num("aimHelper.range", AimAssist.RANGE);
        p.num("aimHelper.speed2", AimAssist.SPEED);
        AimAssist.setMode(p.integer("aimHelper.mode", AimAssist.mode()));
        AimAssist.setVertical(p.bool("aimHelper.vertical", AimAssist.isVertical()));
        p.num("aimHelper.prediction", AimAssist.PREDICTION);
        p.num("aimHelper.humanSpeed2", AimAssist.HUMAN_SPEED);
        p.num("aimHelper.reaction", AimAssist.REACTION);
        p.num("aimHelper.overshoot2", AimAssist.OVERSHOOT);
        p.num("aimHelper.fov", AimAssist.FOV);
        p.num("aimHelper.ignoreMouse", AimAssist.IGNORE_MOUSE);
        AimAssist.setAimAt(p.integer("aimHelper.aimAt", AimAssist.aimAt()));
        AimAssist.setLineOfSight(p.bool("aimHelper.lineOfSight", AimAssist.isLineOfSight()));
        AimAssist.setWhileBlocking(p.bool("aimHelper.whileBlocking", AimAssist.isWhileBlocking()));
        AimAssist.setIgnoreInvisible(p.bool("aimHelper.ignoreInvisible", AimAssist.isIgnoreInvisible()));
        AimAssist.setIgnoreCreative(p.bool("aimHelper.ignoreCreative", AimAssist.isIgnoreCreative()));
        AimAssist.setGround(p.bool("aimHelper.ground", AimAssist.isGround()));
        AimAssist.setKeyMode(p.integer("aimHelper.keyMode", AimAssist.keyMode()));
        AimAssist.setBinding(p.integer("aimHelper.key", AimAssist.keyCode()), p.integer("aimHelper.mouse", AimAssist.mouseButton()));
        HitWheels.setEnabled(p.bool("wheels.enabled", HitWheels.isEnabled()));
        HitWheels.setSpin(p.integer("wheels.spin", HitWheels.spin()));
        HitWheels.setWho(p.integer("wheels.who", HitWheels.who()));
        HitWheels.setHelmet(p.integer("wheels.helmet", HitWheels.helmet()));
        HealthTags.setEnabled(p.bool("tags.enabled", HealthTags.isEnabled()));
        HealthTags.setWho(p.integer("tags.who", HealthTags.who()));
        PearlCatch.setTiming(p.integer("pearlCatch.timing", PearlCatch.timing()));
        PearlCatch.setBinding(p.integer("pearlCatch.key", PearlCatch.keyCode()),
                p.integer("pearlCatch.mouse", PearlCatch.mouseButton()));
        ElytraSwap.setEnabled(p.bool("chestSwap.enabled", ElytraSwap.isEnabled()));
        ElytraSwap.setBinding(p.integer("chestSwap.key", ElytraSwap.keyCode()),
                p.integer("chestSwap.mouse", ElytraSwap.mouseButton()));
        p.num("chestSwap.swapDelay", ElytraSwap.SWAP_DELAY);
        p.num("chestSwap.useDelay", ElytraSwap.USE_DELAY);
        p.num("chestSwap.swapBack", ElytraSwap.SWAP_BACK);
        AutoEat.setEnabled(p.bool("autoEat.enabled", AutoEat.isEnabled()));
        AutoEat.setHungerIndex(p.integer("autoEat.hunger", AutoEat.hungerIndex()));
        AutoFish.setEnabled(p.bool("autoFish.enabled", AutoFish.isEnabled()));
        MlgWater.setPickUp(p.bool("mlg.pickUp", MlgWater.isPickUp()));
        MlgWater.setMinDamageIndex(p.integer("mlg.minDamage", MlgWater.minDamageIndex()));
        WTap.setEnabled(p.bool("wtap.enabled", WTap.isEnabled()));
        WTap.setMode(p.integer("wtap.mode", WTap.mode()));
        // Older saves had the length in game ticks.
        int oldTicks = p.integer("wtap.ticks", -1);
        if (oldTicks >= 0) {
            p.num("wtap.length", WTap.LENGTH, oldTicks * 50, oldTicks * 50);
        } else {
            p.num("wtap.length", WTap.LENGTH);
        }
        p.num("wtap.reaction", WTap.REACTION);
        p.num("wtap.chance", WTap.CHANCE);
        WTap.setOnlySprintHits(p.bool("wtap.onlySprintHits", WTap.isOnlySprintHits()));
        WTap.setAnyAttack(p.bool("wtap.anyAttack", WTap.isAnyAttack()));
        JumpReset.setEnabled(p.bool("jumpReset.enabled", JumpReset.isEnabled()));
        JumpReset.setOnlyWhileSprinting(p.bool("jumpReset.onlySprinting", JumpReset.isOnlyWhileSprinting()));
        UraniumHud.setSpeedHudOn(p.bool("hud.speed", UraniumHud.isSpeedHudOn()));
        UraniumHud.setSpeedHudHigh(p.bool("hud.high", UraniumHud.isSpeedHudHigh()));
        UraniumHud.setWarningsOn(p.bool("hud.warnings", UraniumHud.isWarningsOn()));
        UraniumHud.setRadarOn(p.bool("radar.on", UraniumHud.isRadarOn()));
        UraniumHud.setRadarRange(p.integer("radar.range", UraniumHud.radarRange()));
        UraniumHud.setIgnoreTeam(p.bool("radar.ignoreTeam", UraniumHud.isIgnoreTeam()));
        UraniumHud.setFriends(Arrays.asList(p.string("radar.friends", "").split(",")));
        UraniumHud.setLandingOn(p.bool("landing.on", UraniumHud.isLandingOn()));
        CombatStats.setOn(p.bool("combatStats.on", CombatStats.isOn()));
        PvpHud.setCombo(p.bool("pvpHud.combo", PvpHud.isCombo()));
        AutoPot.setEnabled(p.bool("autoPot.enabled", AutoPot.isEnabled()));
        AutoJump.setEnabled(p.bool("autoJump.enabled", AutoJump.isEnabled()));
        Mc.setKeyboardMode(p.bool("keyboardMode.enabled", Mc.isKeyboardMode()));
        WTap.setHitConfirm(p.bool("wTap.hitConfirm", WTap.isHitConfirm()));
        Calibration.setEnabled(p.bool("calibration.enabled", Calibration.isEnabled()));
        for (String module : InvGuard.QUIET_MODULES) {
            InvGuard.setQuiet(module, p.bool("quietRestocks." + module, false));
        }
        Calibration.setShowAll(p.bool("calibration.showAll", Calibration.isShowAll()));
        p.num("calibration.maxPing", Calibration.MAX_PING);
        PotChain.setEnabled(p.bool("potChain.enabled", PotChain.isEnabled()));
        p.num("potChain.gap", PotChain.GAP);
        SwordBlock.setEnabled(p.bool("swordBlock.enabled", SwordBlock.isEnabled()));
        OldHitBot.setBlockHit(p.bool("oldHitBot.blockHit", OldHitBot.isBlockHit()));
        p.num("oldHitBot.blockTime", OldHitBot.BLOCK_TIME);
        PvpAuto.setBuff(p.bool("autoBuff.enabled", PvpAuto.isBuff()));
        PvpAuto.setBuffSpeed(p.bool("autoBuff.speed", PvpAuto.isBuffSpeed()));
        PvpAuto.setBuffStrength(p.bool("autoBuff.strength", PvpAuto.isBuffStrength()));
        PvpAuto.setBuffFire(p.bool("autoBuff.fire", PvpAuto.isBuffFire()));
        p.num("autoBuff.refresh", PvpAuto.REFRESH);
        PvpAuto.setDebuff(p.bool("autoDebuff.enabled", PvpAuto.isDebuff()));
        p.num("autoDebuff.recast", PvpAuto.RECAST);
        PvpAuto.setAutoRod(p.bool("autoRod.enabled", PvpAuto.isAutoRod()));
        AimAssist.setTracking(p.integer("aimHelper.tracking", AimAssist.tracking()));
        AutoArmor.setEnabled(p.bool("autoArmor.enabled", AutoArmor.isEnabled()));
        AutoArmor.setSwapWorn(p.bool("autoArmor.swapWorn", AutoArmor.isSwapWorn()));
        AutoArmor.setWaitForClear(p.bool("autoArmor.waitForClear", AutoArmor.isWaitForClear()));
        p.num("autoArmor.worn", AutoArmor.WORN);
        p.num("autoArmor.clearRange", AutoArmor.CLEAR_RANGE);
        p.num("autoArmor.speed", AutoArmor.SPEED);
        p.num("hitSelect.holdCap", HitSelect.HOLD_CAP);
        AutoGapple.setHitStreak(p.bool("autoGapple.hitStreak", AutoGapple.isHitStreak()));
        OldHitBot.setReachGate(p.bool("oldHitBot.reachGate", OldHitBot.isReachGate()));
        p.num("oldHitBot.reach", OldHitBot.REACH);
        PotRefill.setWaitForClear(p.bool("potRefill.waitForClear", PotRefill.isWaitForClear()));
        p.num("potRefill.clearRange", PotRefill.CLEAR_RANGE);
        AutoPot.setRegenSkip(p.bool("autoPot.regenSkip", AutoPot.isRegenSkip()));
        UraniumHud.setAllyFilter(p.bool("allyFilter.enabled", UraniumHud.isAllyFilter()));
        PvpKeys.setHealEnabled(p.bool("healChain.enabled", PvpKeys.isHealEnabled()));
        PvpKeys.setHealBinding(p.integer("healChain.key", PvpKeys.healKey()), p.integer("healChain.mouse", PvpKeys.healMouse()));
        PvpKeys.setRodEnabled(p.bool("rodSwap.enabled", PvpKeys.isRodEnabled()));
        PvpKeys.setRodBinding(p.integer("rodSwap.key", PvpKeys.rodKey()), p.integer("rodSwap.mouse", PvpKeys.rodMouse()));
        p.num("rodSwap.time", PvpKeys.ROD_TIME);
        OldHitBot.setEnabled(p.bool("oldHitBot.enabled", OldHitBot.isEnabled()));
        OldHitBot.setPlayersOnly(p.bool("oldHitBot.playersOnly", OldHitBot.isPlayersOnly()));
        OldHitBot.setWeaponOnly(p.bool("oldHitBot.weaponOnly", OldHitBot.isWeaponOnly()));
        OldHitBot.setHoldOnly(p.bool("oldHitBot.holdOnly", OldHitBot.isHoldOnly()));
        OldHitBot.setMacro(p.bool("oldHitBot.macro", OldHitBot.isMacro()));
        OldHitBot.setSwordAfterPot(p.bool("oldHitBot.swordAfterPot", OldHitBot.isSwordAfterPot()));
        p.num("oldHitBot.afterPotSlot", OldHitBot.AFTER_POT_SLOT);
        AutoJump.setWaitCrits(p.bool("autoJump.waitCrits", AutoJump.isWaitCrits()));
        AutoJump.setAxeOnly(p.bool("autoJump.axeOnly", AutoJump.isAxeOnly()));
        p.num("oldHitBot.cps", OldHitBot.CPS);
        OldHitBot.setShake(p.bool("oldHitBot.shake", OldHitBot.isShake()));
        p.num("oldHitBot.shakeStrength", OldHitBot.SHAKE);
        AutoJump.setWhen(p.integer("autoJump.when", AutoJump.when()));
        p.num("autoJump.range", AutoJump.RANGE);
        p.num("autoJump.hold", AutoJump.HOLD);
        AutoPot.setMacro(p.bool("autoPot.macro", AutoPot.isMacro()));
        AutoPot.setToFull(p.bool("autoPot.toFull", AutoPot.isToFull()));
        AutoPot.setThrowAt(p.integer("autoPot.throwAt", AutoPot.throwAt()));
        AutoPot.setSpeed(p.integer("autoPot.speed", AutoPot.speed()));
        p.num("autoPot.health", AutoPot.HEALTH);
        p.num("autoPot.delay", AutoPot.DELAY);
        p.num("autoPot.cooldown", AutoPot.COOLDOWN);
        PotRefill.setEnabled(p.bool("potRefill.enabled", PotRefill.isEnabled()));
        PotRefill.setAuto(p.bool("potRefill.auto", PotRefill.isAuto()));
        PotRefill.setBinding(p.integer("potRefill.key", PotRefill.keyCode()), p.integer("potRefill.mouse", PotRefill.mouseButton()));
        p.num("potRefill.speed", PotRefill.SPEED);
        PvpHud.setPots(p.bool("pvpHud.pots", PvpHud.isPots()));
        PvpHud.setTarget(p.bool("pvpHud.target", PvpHud.isTarget()));
    }

    private static void saveModules(Properties file, String prefix) {
        put(file, prefix, "dash.enabled", SpearDash.isEnabled());
        put(file, prefix, "dash.key", SpearDash.keyCode());
        put(file, prefix, "dash.mouse", SpearDash.mouseButton());
        put(file, prefix, "dash.count", SpearDash.dashCount());
        putNum(file, prefix, "dash.return", SpearDash.RETURN);
        putNum(file, prefix, "dash.swapDelay", SpearDash.SWAP_DELAY);
        putNum(file, prefix, "dash.jabDelay", SpearDash.JAB_DELAY);
        putNum(file, prefix, "dash.chainGap", SpearDash.CHAIN_GAP);
        put(file, prefix, "dash.flatMode", SpearDash.flatMode());
        put(file, prefix, "dash.readySound", SpearDash.isReadySound());
        put(file, prefix, "dash.fromSlot", SpearDash.fromSlot());
        put(file, prefix, "shield.enabled", AutoStun.isEnabled());
        put(file, prefix, "shield.key", AutoStun.keyCode());
        put(file, prefix, "shield.mouse", AutoStun.mouseButton());
        put(file, prefix, "shield.hits", AutoStun.axeHits());
        put(file, prefix, "shield.onClick", AutoStun.isOnAttackClick());
        put(file, prefix, "shield.anyAttack", AutoStun.isAnyAttack());
        put(file, prefix, "shield.timing", AutoStun.timing());
        put(file, prefix, "dragClick.enabled", DragClick.isEnabled());
        put(file, prefix, "dragClick.buttons", DragClick.buttons());
        putNum(file, prefix, "dragClick.cps", DragClick.CPS);
        put(file, prefix, "fastUse.enabled", FastUse.isEnabled());
        putNum(file, prefix, "fastUse.cps", FastUse.CPS);
        put(file, prefix, "skyblockChat.enabled", SkyBlockChat.isEnabled());
        put(file, prefix, "skyblockMode.enabled", SkyBlockMode.isEnabled());
        putNum(file, prefix, "skyblockMode.panelSize", SkyBlockMode.PANEL_SIZE);
        put(file, prefix, "skyblockMode.panelX", SkyBlockMode.panelX());
        put(file, prefix, "skyblockMode.panelY", SkyBlockMode.panelY());
        put(file, prefix, "skyblockMode.folded", SkyBlockMode.isFolded());
        putNum(file, prefix, "skyblockMode.panelWidth", SkyBlockMode.PANEL_WIDTH);
        put(file, prefix, "skyblockMode.priceBox", SkyMarket.isPriceBox());
        put(file, prefix, "skyblockMode.chestProfit", SkyMarket.isChestProfit());
        put(file, prefix, "skyblockMode.chart", SkyMarket.isChart());
        for (int i = 0; i < SkyMarket.TOOLS.length; i++) {
            put(file, prefix, "skyblockMode." + SkyMarket.TOOLS[i][0], SkyMarket.TOOL_ON[i]);
        }
        put(file, prefix, "routes.enabled", RouteRecorder.isEnabled());
        put(file, prefix, "cropBreaker.enabled", CropBreaker.isEnabled());
        put(file, prefix, "routes.mode", RouteRecorder.mode());
        put(file, prefix, "routes.storage", RouteRecorder.isStorageRoute());
        putNum(file, prefix, "routes.switchBelow", RouteRecorder.SWITCH_BELOW);
        for (SkyBlock.Feature feature : SkyBlock.features()) {
            put(file, prefix, "sb." + feature.id() + ".enabled", feature.isEnabled());
            for (var num : feature.nums().entrySet()) {
                putNum(file, prefix, "sb." + feature.id() + "." + num.getKey(), num.getValue());
            }
        }
        put(file, prefix, "shield.mace", AutoStun.isMaceFollowUp());
        putNum(file, prefix, "shield.chance", AutoStun.CHANCE);
        putNum(file, prefix, "shield.swapDelay", AutoStun.SWAP_DELAY);
        putNum(file, prefix, "shield.hitDelay", AutoStun.HIT_DELAY);
        putNum(file, prefix, "shield.betweenHits", AutoStun.BETWEEN_HITS);
        putNum(file, prefix, "shield.axeToMace", AutoStun.AXE_TO_MACE);
        putNum(file, prefix, "shield.swapBack", AutoStun.SWAP_BACK);
        put(file, prefix, "maceSwap.enabled", MaceSwap.isEnabled());
        put(file, prefix, "maceSwap.preswap", MaceSwap.isPreswap());
        put(file, prefix, "maceSwap.swapBack", MaceSwap.isSwapBack());
        putNum(file, prefix, "maceSwap.preswapRange", MaceSwap.PRESWAP_RANGE);
        put(file, prefix, "maceSwap.groundBreach", MaceSwap.isGroundBreach());
        putNum(file, prefix, "maceSwap.breachArmor", MaceSwap.BREACH_ARMOR);
        put(file, prefix, "elytraMace.enabled", ElytraMace.isEnabled());
        put(file, prefix, "elytraMace.glideAgain", ElytraMace.isGlideAgain());
        put(file, prefix, "webEscape.enabled", WebEscape.isEnabled());
        put(file, prefix, "webEscape.pickUp", WebEscape.isPickUp());
        put(file, prefix, "webEscape.onFire", WebEscape.isOnFire());
        put(file, prefix, "webTrap.enabled", AutoWeb.isEnabled());
        put(file, prefix, "webTrap.key", AutoWeb.keyCode());
        put(file, prefix, "webTrap.mouse", AutoWeb.mouseButton());
        put(file, prefix, "webTrap.drain", AutoWeb.isDrain());
        put(file, prefix, "mlg.enabled", MlgWater.isEnabled());
        put(file, prefix, "windClutch.enabled", WindClutch.isEnabled());
        put(file, prefix, "autoTotem.enabled", AutoTotem.isEnabled());
        put(file, prefix, "autoTotem.mode", AutoTotem.mode());
        putNum(file, prefix, "autoTotem.reaction", AutoTotem.REACTION);
        putNum(file, prefix, "autoTotem.stepDelay", AutoTotem.STEP_DELAY);
        put(file, prefix, "autoWeapon.enabled", AutoWeapon.isEnabled());
        put(file, prefix, "autoWeapon.anyAttack", AutoWeapon.isAnyAttack());
        putNum(file, prefix, "autoWeapon.chance", AutoWeapon.CHANCE);
        put(file, prefix, "reachSwap.enabled", ReachSwap.isEnabled());
        put(file, prefix, "reachSwap.mode", ReachSwap.mode());
        putNum(file, prefix, "reachSwap.switchBack", ReachSwap.SWITCH_BACK);
        putNum(file, prefix, "autoWeapon.swapDelay", AutoWeapon.SWAP_DELAY);
        putNum(file, prefix, "autoWeapon.hitDelay", AutoWeapon.HIT_DELAY);
        put(file, prefix, "autoGapple.enabled", AutoGapple.isEnabled());
        put(file, prefix, "autoGapple.health", AutoGapple.healthIndex());
        put(file, prefix, "autoTool.enabled", AutoTool.isEnabled());
        put(file, prefix, "autoTool.swapBack", AutoTool.isSwapBack());
        put(file, prefix, "util.autoSprint", Utilities.isAutoSprint());
        put(file, prefix, "util.fullbright", Utilities.isFullbright());
        put(file, prefix, "util.zoom", Utilities.isZoom());
        put(file, prefix, "util.zoomSmooth", Utilities.isZoomSmooth());
        put(file, prefix, "util.zoomFactor", Utilities.zoomFactor());
        put(file, prefix, "util.zoomKey", Utilities.zoomKey());
        put(file, prefix, "util.zoomMouse", Utilities.zoomMouse());
        put(file, prefix, "util.autoRespawn", Utilities.isAutoRespawn());
        put(file, prefix, "util.deathCoords", Utilities.isDeathCoords());
        put(file, prefix, "util.autoWalk", Utilities.isAutoWalk());
        put(file, prefix, "util.clearWeather", Weather.isEnabled());
        put(file, prefix, "util.weatherMode", Weather.modeLabel());
        put(file, prefix, "util.weatherBars", Weather.isBars());
        put(file, prefix, "macros.enabled", Macros.isEnabled());
        put(file, prefix, "atlas.enabled", WorldAtlas.isEnabled());
        put(file, prefix, "baseFinder.enabled", BaseFinder.isEnabled());
        put(file, prefix, "baseFinder.alerts", BaseFinder.isAlerts());
        put(file, prefix, "baseFinder.labels", BaseFinder.isLabels());
        put(file, prefix, "baseFinder.tunnels", BaseFinder.isTunnels());
        putNum(file, prefix, "baseFinder.stashSize", BaseFinder.STASH_SIZE);
        putNum(file, prefix, "baseFinder.minScore", BaseFinder.MIN_SCORE);
        put(file, prefix, "trails.enabled", ChunkTrails.isEnabled());
        put(file, prefix, "trails.show", ChunkTrails.showLabel());
        put(file, prefix, "trails.showNew", ChunkTrails.isShowNew());
        put(file, prefix, "highway.enabled", HighwayHelper.isEnabled());
        put(file, prefix, "highway.lock", HighwayHelper.isLock());
        put(file, prefix, "highway.gap", HighwayHelper.isGapWarn());
        put(file, prefix, "highway.branches", HighwayHelper.isBranches());
        put(file, prefix, "highway.roofHoles", HighwayHelper.isRoofHoles());
        put(file, prefix, "baseGuard.enabled", BaseGuard.isEnabled());
        put(file, prefix, "baseGuard.alarm", BaseGuard.isAlarm());
        put(file, prefix, "baseGuard.guard", BaseGuard.isGuard());
        put(file, prefix, "baseGuard.base", BaseGuard.base());
        putNum(file, prefix, "baseGuard.radius", BaseGuard.RADIUS);
        putNum(file, prefix, "baseGuard.guardRange", BaseGuard.GUARD_RANGE);
        put(file, prefix, "autoReconnect.enabled", AutoReconnect.isEnabled());
        put(file, prefix, "archive.enabled", Archive.isEnabled());
        put(file, prefix, "noFall.enabled", NoFall.isEnabled());
        put(file, prefix, "anchorCrystal.enabled", AnchorCrystal.isEnabled());
        put(file, prefix, "spearMace.enabled", SpearMace.isEnabled());
        put(file, prefix, "reach.enabled", Reach.isEnabled());
        put(file, prefix, "aimLock.enabled", AimLock.isEnabled());
        put(file, prefix, "aimLock.anyItem", AimLock.isAnyItem());
        putNum(file, prefix, "aimLock.nudgeSpeed", AimLock.NUDGE_SPEED);
        putNum(file, prefix, "aimLock.nudgeAngle", AimLock.NUDGE_ANGLE);
        putNum(file, prefix, "aimLock.range", AimLock.RANGE);
        putNum(file, prefix, "aimLock.longest", AimLock.LONGEST);
        putNum(file, prefix, "aimLock.freeAfter", AimLock.FREE_AFTER);
        put(file, prefix, "autoBow.enabled", AutoBow.isEnabled());
        put(file, prefix, "autoBow.mobs", AutoBow.isMobs());
        putNum(file, prefix, "autoBow.sensitivity", AutoBow.SENSITIVITY);
        put(file, prefix, "reach.blocks", Reach.isBlocks());
        putNum(file, prefix, "reach.entity", Reach.ENTITY);
        put(file, prefix, "spearMace.wait", SpearMace.isWaitProtection());
        put(file, prefix, "anchorCrystal.anchor", AnchorCrystal.isAnchor());
        put(file, prefix, "anchorCrystal.macro", AnchorCrystal.isMacro());
        put(file, prefix, "anchorCrystal.crystal", AnchorCrystal.isCrystal());
        putNum(file, prefix, "anchorCrystal.speed", AnchorCrystal.SPEED);
        putNum(file, prefix, "flight.speed", Flight.SPEED);
        put(file, prefix, "noFall.keepSlams", NoFall.isKeepSlams());
        put(file, prefix, "chestSwap.replace", ElytraSwap.isReplace());
        putNum(file, prefix, "chestSwap.replaceAt", ElytraSwap.REPLACE_AT);
        put(file, prefix, "atlas.players", WorldAtlas.isTrackPlayers());
        put(file, prefix, "customHud.enabled", CustomHud.isEnabled());
        put(file, prefix, "entitySearch.enabled", EntitySearch.isEnabled());
        put(file, prefix, "entitySearch.mobs", EntitySearch.query());
        put(file, prefix, "entitySearch.color", EntitySearch.colorLabel());
        put(file, prefix, "entitySearch.pulse", EntitySearch.isPulse());
        put(file, prefix, "entitySearch.labels", EntitySearch.isLabels());
        putNum(file, prefix, "entitySearch.fill", EntitySearch.FILL);
        putNum(file, prefix, "entitySearch.edge", EntitySearch.EDGE);
        put(file, prefix, "noDebuffs.enabled", NoDebuffs.isEnabled());
        put(file, prefix, "noDebuffs.blindness", NoDebuffs.isBlindness());
        put(file, prefix, "noDebuffs.nausea", NoDebuffs.isNausea());
        put(file, prefix, "noDebuffs.darkness", NoDebuffs.isDarkness());
        put(file, prefix, "noDebuffs.steadyFov", NoDebuffs.isSteadyFov());
        put(file, prefix, "freeCam.key", FreeCam.keyCode());
        put(file, prefix, "freeCam.mouse", FreeCam.mouseButton());
        putNum(file, prefix, "freeCam.speed", FreeCam.SPEED);
        put(file, prefix, "blockSearch.enabled", BlockSearch.isEnabled());
        put(file, prefix, "blockSearch.blocks", BlockSearch.query());
        put(file, prefix, "blockSearch.color", BlockSearch.colorLabel());
        put(file, prefix, "blockSearch.pulse", BlockSearch.isPulse());
        put(file, prefix, "blockSearch.woolGreen", BlockSearch.isWoolGreen());
        putNum(file, prefix, "blockSearch.fill", BlockSearch.FILL);
        putNum(file, prefix, "blockSearch.edge", BlockSearch.EDGE);
        put(file, prefix, "util.hitSound", Utilities.isHitSound());
        put(file, prefix, "util.hideOtherClients", HudFilter.isEnabled());
        put(file, prefix, "util.hideOtherClients.sources", HudFilter.hiddenSetting());
        put(file, prefix, "util.middleClickFriend", Utilities.isMiddleClickFriend());
        put(file, prefix, "quickThrow.enabled", QuickThrow.isEnabled());
        put(file, prefix, "quickThrow.item", QuickThrow.item());
        put(file, prefix, "quickThrow.key", QuickThrow.keyCode());
        put(file, prefix, "quickThrow.mouse", QuickThrow.mouseButton());
        putNum(file, prefix, "quickThrow.swapDelay", QuickThrow.SWAP_DELAY);
        putNum(file, prefix, "quickThrow.throwDelay", QuickThrow.THROW_DELAY);
        putNum(file, prefix, "quickThrow.swapBack", QuickThrow.SWAP_BACK);
        put(file, prefix, "pearlCatch.enabled", PearlCatch.isEnabled());
        put(file, prefix, "pearlCatch.onRightClick", PearlCatch.isOnRightClick());
        put(file, prefix, "hit.enabled", TriggerBot.isEnabled());
        putNum(file, prefix, "hit.chance", TriggerBot.CHANCE);
        put(file, prefix, "hit.auto", TriggerBot.isAuto());
        put(file, prefix, "hit.offHolding", TriggerBot.offHoldingMask());
        put(file, prefix, "hit.signs", TriggerBot.signsMask());
        put(file, prefix, "hit.randomDelay", TriggerBot.isRandomDelay());
        put(file, prefix, "hit.critWait", TriggerBot.isCritWait());
        putNum(file, prefix, "hit.delay", TriggerBot.DELAY);
        put(file, prefix, "slamSaver.enabled", HitSelect.isEnabled());
        put(file, prefix, "knockbackSteer.enabled", KnockbackDisplacement.isEnabled());
        putNum(file, prefix, "knockbackSteer.maxTurn", KnockbackDisplacement.MAX_TURN);
        put(file, prefix, "knockbackSteer.mode", KnockbackDisplacement.mode());
        put(file, prefix, "slamFollowUp.enabled", SlamCombo.isEnabled());
        put(file, prefix, "slamSteer.enabled", TargetStrafe.isEnabled());
        put(file, prefix, "slamMeter.enabled", SlamMeter.isEnabled());
        put(file, prefix, "punishAlerts.enabled", CombatAlerts.isEnabled());
        put(file, prefix, "punishAlerts.sound", CombatAlerts.isSound());
        put(file, prefix, "cartHighTier.enabled", CrossbowCart.isEnabled());
        put(file, prefix, "cartLowTier.enabled", BowCart.isEnabled());
        put(file, prefix, "cartHighTier.shoot", CrossbowCart.isShoot());
        putNum(file, prefix, "cartHighTier.delay", CrossbowCart.DELAY);
        putNum(file, prefix, "cartHighTier.chance", CrossbowCart.CHANCE);
        putNum(file, prefix, "cartHighTier.guardUnder", CrossbowCart.GUARD_UNDER);
        putNum(file, prefix, "cartLowTier.chance", BowCart.CHANCE);
        put(file, prefix, "cartLowTier.lowestDraw", BowCart.isLowestDraw());
        put(file, prefix, "cartLowTier.look", BowCart.look());
        put(file, prefix, "armorSlots.enabled", ArmorHud.isEnabled());
        put(file, prefix, "cartBlock.enabled", AntiCart.isEnabled());
        putNum(file, prefix, "cartBlock.range", AntiCart.RANGE);
        putNum(file, prefix, "cartBlock.blocks", AntiCart.BLOCKS);
        put(file, prefix, "cartBlock.jumpBlock", AntiCart.isJumpBlock());
        put(file, prefix, "cartBlock.alert", AntiCart.isAlert());
        put(file, prefix, "cartBlock.onlySeen", AntiCart.isOnlySeen());
        putNum(file, prefix, "cartBlock.reaction", AntiCart.REACTION);
        put(file, prefix, "cartBlock.spiderSense", AntiCart.isSpiderSense());
        putNum(file, prefix, "cartBlock.alertRange", AntiCart.ALERT_RANGE);
        put(file, prefix, "armorSlots.alerts", ArmorHud.isAlerts());
        put(file, prefix, "cartLowTier.crossbowToo", BowCart.isCrossbowToo());
        putNum(file, prefix, "cartLowTier.delay", BowCart.DELAY);
        put(file, prefix, "cartHighTier.replenish", CrossbowCart.isReplenish());
        put(file, prefix, "cartHighTier.inventoryCrossbow", InvCrossbow.isEnabled());
        put(file, prefix, "cart.speed", Cart.speedIndex());
        put(file, prefix, "cartLowTier.replenish", BowCart.isReplenish());
        put(file, prefix, "popChams.enabled", PopChams.isEnabled());
        put(file, prefix, "twoAm.enabled", MinimalHud.isEnabled());
        put(file, prefix, "playStyle.cracked", PlayStyle.isCracked());
        put(file, prefix, "cartHighTier.autoReload", CrossbowCart.isAutoReload());
        put(file, prefix, "cartHighTier.hardSwitch", CrossbowCart.isHardSwitch());
        put(file, prefix, "cartHighTier.overload", CrossbowCart.isOverload());
        put(file, prefix, "cartHighTier.smoothLook", CrossbowCart.isSmoothLook());
        put(file, prefix, "cart.macro", Cart.isMacro());
        put(file, prefix, "cart.selfGuard", SelfBlast.mode());
        put(file, prefix, "cartLowTier.autoReload", BowCart.isAutoReload());
        put(file, prefix, "damageParticles.enabled", DamageParticles.isEnabled());
        put(file, prefix, "worldSlash.enabled", KillAura.isEnabled());
        putNum(file, prefix, "worldSlash.range", KillAura.RANGE);
        putNum(file, prefix, "worldSlash.speed", KillAura.SPEED);
        putNum(file, prefix, "worldSlash.fov", KillAura.FOV);
        putNum(file, prefix, "worldSlash.reaction", KillAura.REACTION);
        putNum(file, prefix, "worldSlash.chance", KillAura.CHANCE);
        put(file, prefix, "worldSlash.mobs", KillAura.isMobs());
        put(file, prefix, "worldSlash.mode", KillAura.modeLabel());
        put(file, prefix, "worldSlash.stopAfter", KillAura.stopAfterLabel());
        put(file, prefix, "worldSlash.glow", WeaponGlow.isEnabled());
        putNum(file, prefix, "worldSlash.wurstRange", WurstAura.RANGE);
        putNum(file, prefix, "worldSlash.wurstSpeed", WurstAura.SPEED);
        putNum(file, prefix, "worldSlash.wurstRandom", WurstAura.RANDOM_MS);
        putNum(file, prefix, "worldSlash.wurstFov", WurstAura.FOV);
        put(file, prefix, "worldSlash.wurstPriority", WurstAura.priorityLabel());
        put(file, prefix, "worldSlash.wurstAim", WurstAura.aimLabel());
        put(file, prefix, "worldSlash.wurstSwing", WurstAura.swingLabel());
        put(file, prefix, "worldSlash.wurstLineOfSight", WurstAura.isLineOfSight());
        put(file, prefix, "worldSlash.wurstDamageIndicator", WurstAura.isDamageIndicator());
        put(file, prefix, "aimHelper.enabled", AimAssist.isEnabled());
        put(file, prefix, "aimHelper.driftLock", AimAssist.isDriftLock());
        putNum(file, prefix, "aimHelper.range", AimAssist.RANGE);
        putNum(file, prefix, "aimHelper.speed2", AimAssist.SPEED);
        put(file, prefix, "aimHelper.mode", AimAssist.mode());
        put(file, prefix, "aimHelper.vertical", AimAssist.isVertical());
        putNum(file, prefix, "aimHelper.prediction", AimAssist.PREDICTION);
        putNum(file, prefix, "aimHelper.humanSpeed2", AimAssist.HUMAN_SPEED);
        putNum(file, prefix, "aimHelper.reaction", AimAssist.REACTION);
        putNum(file, prefix, "aimHelper.overshoot2", AimAssist.OVERSHOOT);
        putNum(file, prefix, "aimHelper.fov", AimAssist.FOV);
        putNum(file, prefix, "aimHelper.ignoreMouse", AimAssist.IGNORE_MOUSE);
        put(file, prefix, "aimHelper.aimAt", AimAssist.aimAt());
        put(file, prefix, "aimHelper.lineOfSight", AimAssist.isLineOfSight());
        put(file, prefix, "aimHelper.whileBlocking", AimAssist.isWhileBlocking());
        put(file, prefix, "aimHelper.ignoreInvisible", AimAssist.isIgnoreInvisible());
        put(file, prefix, "aimHelper.ignoreCreative", AimAssist.isIgnoreCreative());
        put(file, prefix, "aimHelper.ground", AimAssist.isGround());
        put(file, prefix, "aimHelper.keyMode", AimAssist.keyMode());
        put(file, prefix, "aimHelper.key", AimAssist.keyCode());
        put(file, prefix, "aimHelper.mouse", AimAssist.mouseButton());
        put(file, prefix, "wheels.enabled", HitWheels.isEnabled());
        put(file, prefix, "wheels.spin", HitWheels.spin());
        put(file, prefix, "wheels.who", HitWheels.who());
        put(file, prefix, "wheels.helmet", HitWheels.helmet());
        put(file, prefix, "tags.enabled", HealthTags.isEnabled());
        put(file, prefix, "tags.who", HealthTags.who());
        put(file, prefix, "pearlCatch.timing", PearlCatch.timing());
        put(file, prefix, "pearlCatch.key", PearlCatch.keyCode());
        put(file, prefix, "pearlCatch.mouse", PearlCatch.mouseButton());
        put(file, prefix, "chestSwap.enabled", ElytraSwap.isEnabled());
        put(file, prefix, "chestSwap.key", ElytraSwap.keyCode());
        put(file, prefix, "chestSwap.mouse", ElytraSwap.mouseButton());
        putNum(file, prefix, "chestSwap.swapDelay", ElytraSwap.SWAP_DELAY);
        putNum(file, prefix, "chestSwap.useDelay", ElytraSwap.USE_DELAY);
        putNum(file, prefix, "chestSwap.swapBack", ElytraSwap.SWAP_BACK);
        put(file, prefix, "autoEat.enabled", AutoEat.isEnabled());
        put(file, prefix, "autoEat.hunger", AutoEat.hungerIndex());
        put(file, prefix, "autoFish.enabled", AutoFish.isEnabled());
        put(file, prefix, "mlg.pickUp", MlgWater.isPickUp());
        put(file, prefix, "mlg.minDamage", MlgWater.minDamageIndex());
        put(file, prefix, "wtap.enabled", WTap.isEnabled());
        put(file, prefix, "wtap.mode", WTap.mode());
        putNum(file, prefix, "wtap.length", WTap.LENGTH);
        putNum(file, prefix, "wtap.reaction", WTap.REACTION);
        putNum(file, prefix, "wtap.chance", WTap.CHANCE);
        put(file, prefix, "wtap.onlySprintHits", WTap.isOnlySprintHits());
        put(file, prefix, "wtap.anyAttack", WTap.isAnyAttack());
        put(file, prefix, "jumpReset.enabled", JumpReset.isEnabled());
        put(file, prefix, "jumpReset.onlySprinting", JumpReset.isOnlyWhileSprinting());
        put(file, prefix, "hud.speed", UraniumHud.isSpeedHudOn());
        put(file, prefix, "hud.high", UraniumHud.isSpeedHudHigh());
        put(file, prefix, "hud.warnings", UraniumHud.isWarningsOn());
        put(file, prefix, "radar.on", UraniumHud.isRadarOn());
        put(file, prefix, "radar.range", UraniumHud.radarRange());
        put(file, prefix, "radar.ignoreTeam", UraniumHud.isIgnoreTeam());
        put(file, prefix, "radar.friends", String.join(",", UraniumHud.friends()));
        put(file, prefix, "landing.on", UraniumHud.isLandingOn());
        put(file, prefix, "combatStats.on", CombatStats.isOn());
        put(file, prefix, "pvpHud.combo", PvpHud.isCombo());
        put(file, prefix, "autoPot.enabled", AutoPot.isEnabled());
        put(file, prefix, "autoJump.enabled", AutoJump.isEnabled());
        put(file, prefix, "keyboardMode.enabled", Mc.isKeyboardMode());
        put(file, prefix, "wTap.hitConfirm", WTap.isHitConfirm());
        put(file, prefix, "calibration.enabled", Calibration.isEnabled());
        for (String module : InvGuard.QUIET_MODULES) {
            put(file, prefix, "quietRestocks." + module, InvGuard.isQuiet(module));
        }
        put(file, prefix, "calibration.showAll", Calibration.isShowAll());
        putNum(file, prefix, "calibration.maxPing", Calibration.MAX_PING);
        put(file, prefix, "potChain.enabled", PotChain.isEnabled());
        putNum(file, prefix, "potChain.gap", PotChain.GAP);
        put(file, prefix, "swordBlock.enabled", SwordBlock.isEnabled());
        put(file, prefix, "oldHitBot.blockHit", OldHitBot.isBlockHit());
        putNum(file, prefix, "oldHitBot.blockTime", OldHitBot.BLOCK_TIME);
        put(file, prefix, "autoBuff.enabled", PvpAuto.isBuff());
        put(file, prefix, "autoBuff.speed", PvpAuto.isBuffSpeed());
        put(file, prefix, "autoBuff.strength", PvpAuto.isBuffStrength());
        put(file, prefix, "autoBuff.fire", PvpAuto.isBuffFire());
        putNum(file, prefix, "autoBuff.refresh", PvpAuto.REFRESH);
        put(file, prefix, "autoDebuff.enabled", PvpAuto.isDebuff());
        putNum(file, prefix, "autoDebuff.recast", PvpAuto.RECAST);
        put(file, prefix, "autoRod.enabled", PvpAuto.isAutoRod());
        put(file, prefix, "aimHelper.tracking", AimAssist.tracking());
        put(file, prefix, "autoArmor.enabled", AutoArmor.isEnabled());
        put(file, prefix, "autoArmor.swapWorn", AutoArmor.isSwapWorn());
        put(file, prefix, "autoArmor.waitForClear", AutoArmor.isWaitForClear());
        putNum(file, prefix, "autoArmor.worn", AutoArmor.WORN);
        putNum(file, prefix, "autoArmor.clearRange", AutoArmor.CLEAR_RANGE);
        putNum(file, prefix, "autoArmor.speed", AutoArmor.SPEED);
        putNum(file, prefix, "hitSelect.holdCap", HitSelect.HOLD_CAP);
        put(file, prefix, "autoGapple.hitStreak", AutoGapple.isHitStreak());
        put(file, prefix, "oldHitBot.reachGate", OldHitBot.isReachGate());
        putNum(file, prefix, "oldHitBot.reach", OldHitBot.REACH);
        put(file, prefix, "potRefill.waitForClear", PotRefill.isWaitForClear());
        putNum(file, prefix, "potRefill.clearRange", PotRefill.CLEAR_RANGE);
        put(file, prefix, "autoPot.regenSkip", AutoPot.isRegenSkip());
        put(file, prefix, "allyFilter.enabled", UraniumHud.isAllyFilter());
        put(file, prefix, "healChain.enabled", PvpKeys.isHealEnabled());
        put(file, prefix, "healChain.key", PvpKeys.healKey());
        put(file, prefix, "healChain.mouse", PvpKeys.healMouse());
        put(file, prefix, "rodSwap.enabled", PvpKeys.isRodEnabled());
        put(file, prefix, "rodSwap.key", PvpKeys.rodKey());
        put(file, prefix, "rodSwap.mouse", PvpKeys.rodMouse());
        putNum(file, prefix, "rodSwap.time", PvpKeys.ROD_TIME);
        put(file, prefix, "oldHitBot.enabled", OldHitBot.isEnabled());
        put(file, prefix, "oldHitBot.playersOnly", OldHitBot.isPlayersOnly());
        put(file, prefix, "oldHitBot.weaponOnly", OldHitBot.isWeaponOnly());
        put(file, prefix, "oldHitBot.holdOnly", OldHitBot.isHoldOnly());
        put(file, prefix, "oldHitBot.macro", OldHitBot.isMacro());
        put(file, prefix, "oldHitBot.swordAfterPot", OldHitBot.isSwordAfterPot());
        putNum(file, prefix, "oldHitBot.afterPotSlot", OldHitBot.AFTER_POT_SLOT);
        put(file, prefix, "autoJump.waitCrits", AutoJump.isWaitCrits());
        put(file, prefix, "autoJump.axeOnly", AutoJump.isAxeOnly());
        putNum(file, prefix, "oldHitBot.cps", OldHitBot.CPS);
        put(file, prefix, "oldHitBot.shake", OldHitBot.isShake());
        putNum(file, prefix, "oldHitBot.shakeStrength", OldHitBot.SHAKE);
        put(file, prefix, "autoJump.when", AutoJump.when());
        putNum(file, prefix, "autoJump.range", AutoJump.RANGE);
        putNum(file, prefix, "autoJump.hold", AutoJump.HOLD);
        put(file, prefix, "autoPot.macro", AutoPot.isMacro());
        put(file, prefix, "autoPot.toFull", AutoPot.isToFull());
        put(file, prefix, "autoPot.throwAt", AutoPot.throwAt());
        put(file, prefix, "autoPot.speed", AutoPot.speed());
        putNum(file, prefix, "autoPot.health", AutoPot.HEALTH);
        putNum(file, prefix, "autoPot.delay", AutoPot.DELAY);
        putNum(file, prefix, "autoPot.cooldown", AutoPot.COOLDOWN);
        put(file, prefix, "potRefill.enabled", PotRefill.isEnabled());
        put(file, prefix, "potRefill.auto", PotRefill.isAuto());
        put(file, prefix, "potRefill.key", PotRefill.keyCode());
        put(file, prefix, "potRefill.mouse", PotRefill.mouseButton());
        putNum(file, prefix, "potRefill.speed", PotRefill.SPEED);
        put(file, prefix, "pvpHud.pots", PvpHud.isPots());
        put(file, prefix, "pvpHud.target", PvpHud.isTarget());
    }

    /**
     * The server you are on, as its address without the default port; "singleplayer" in
     * your own world and "none" in the menus.
     */
    static String currentServer(Minecraft minecraft) {
        if (minecraft.hasSingleplayerServer()) {
            return "singleplayer";
        }
        ServerData server = minecraft.getCurrentServer();
        if (server == null || server.ip == null || server.ip.isBlank()) {
            return "none";
        }
        String address = server.ip.trim().toLowerCase(Locale.ROOT);
        return address.endsWith(":25565") ? address.substring(0, address.length() - 6) : address;
    }

    /** False on servers where you turned combat modules off. */
    static boolean combatAllowed(Minecraft minecraft) {
        return !COMBAT_OFF.contains(currentServer(minecraft));
    }

    static void toggleCombatHere(Minecraft minecraft) {
        String server = currentServer(minecraft);
        if (!COMBAT_OFF.remove(server)) {
            COMBAT_OFF.add(server);
        }
    }

    static boolean hasOwnSettings(Minecraft minecraft) {
        return OWN_SETTINGS.contains(currentServer(minecraft));
    }

    /**
     * Turning own settings on copies what you have now into this server's section; turning
     * it off goes back to your defaults (the server's section is kept for next time).
     */
    static void toggleOwnSettingsHere(Minecraft minecraft) {
        String server = currentServer(minecraft);
        if (OWN_SETTINGS.remove(server)) {
            save(minecraft);
            load(minecraft);
        } else {
            OWN_SETTINGS.add(server);
            save(minecraft);
        }
    }

    private static Properties read(Minecraft minecraft) {
        Properties file = new Properties();
        Path path = file(minecraft);
        if (Files.isRegularFile(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                file.load(reader);
            } catch (IOException | IllegalArgumentException exception) {
                return new Properties(); // unreadable: keep the defaults
            }
        }
        return file;
    }

    private static Path file(Minecraft minecraft) {
        Path config = minecraft.gameDirectory.toPath().resolve("config");
        Path file = config.resolve(FILE_NAME);
        Path old = config.resolve(OLD_FILE_NAME);
        if (!java.nio.file.Files.exists(file) && java.nio.file.Files.isRegularFile(old)) {
            try {
                java.nio.file.Files.copy(old, file);
                UraniumLog.log("settings: copied your settings from " + OLD_FILE_NAME + " to " + FILE_NAME);
            } catch (java.io.IOException ignored) {
                return old; // couldn't copy: keep using the old file
            }
        }
        return file;
    }

    private static List<String> list(Properties file, String key) {
        return Arrays.stream(file.getProperty(key, "").split(","))
                .map(String::trim).filter(entry -> !entry.isEmpty()).toList();
    }

    private static void put(Properties file, String prefix, String key, Object value) {
        file.setProperty(prefix + key, String.valueOf(value));
    }

    /** A slider: a range as key.min and key.max, a single value under the key itself. */
    private static void putNum(Properties file, String prefix, String key, Num num) {
        if (num.range) {
            put(file, prefix, key + ".min", num.low());
            put(file, prefix, key + ".max", num.high());
        } else {
            put(file, prefix, key, num.low());
        }
    }

    private static int integer(Properties file, String key, int fallback) {
        try {
            return Integer.parseInt(file.getProperty(key, "").trim());
        } catch (NumberFormatException exception) {
            return fallback;
        }
    }

    /** Reads a module setting from a server's section, falling back to your defaults. */
    private record Profile(Properties file, String prefix) {
        String string(String key, String fallback) {
            String value = file.getProperty(prefix + key);
            if (value == null) {
                value = file.getProperty(key);
            }
            return value == null ? fallback : value.trim();
        }

        boolean bool(String key, boolean fallback) {
            String value = string(key, null);
            return value == null ? fallback : Boolean.parseBoolean(value);
        }

        int integer(String key, int fallback) {
            try {
                return Integer.parseInt(string(key, ""));
            } catch (NumberFormatException exception) {
                return fallback;
            }
        }

        /** A slider saved by putNum; what it has now if the file has nothing. */
        void num(String key, Num num) {
            num(key, num, num.low(), num.high());
        }

        void num(String key, Num num, int lowFallback, int highFallback) {
            if (num.range) {
                num.set(integer(key + ".min", lowFallback), integer(key + ".max", highFallback));
            } else {
                num.set(integer(key, lowFallback), 0);
            }
        }
    }
}
