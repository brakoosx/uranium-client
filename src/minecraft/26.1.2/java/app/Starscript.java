package app;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;

/**
 * Uranium's take on Meteor's Starscript: text with {expressions} in it, worked out every time
 * it's drawn. "XYZ {round(player.x)} {round(player.y)} {round(player.z)}".
 *
 * Inside the braces: numbers, "strings", true/false, variables (player.health, fps, ...),
 * + - * / %, == != < > <= >=, and / or / not (or && || !), a ? b : c, brackets, and
 * functions: round(x) round(x, 1) floor ceil abs sqrt min max upper lower len pad(x, 5).
 * + joins text when either side is text. {{ writes a plain {. Color codes: & or § then 0-9 a-f
 * k-o r ("&aGreen {fps}").
 *
 * A mistake in a template shows as red text where the template would be, instead of crashing.
 * Templates are parsed once and kept; variables are read fresh each time.
 */
final class Starscript {
    private static final Map<String, Supplier<Object>> VARS = new LinkedHashMap<>();
    private static final Map<String, Function<Object[], Object>> FUNCTIONS = new LinkedHashMap<>();
    private static final Map<String, Template> CACHE = new ConcurrentHashMap<>();
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm");

    private Starscript() {}

    /** Thrown for a template mistake; its message is shown in red. */
    static final class ScriptError extends RuntimeException {
        ScriptError(String message) {
            super(message);
        }
    }

    private interface Node {
        Object eval();
    }

    private record Template(List<Object> parts, String error) {}

    /** The template with every {expression} filled in, and & color codes turned into §. */
    static String run(String template) {
        Template compiled = CACHE.computeIfAbsent(template, Starscript::compile);
        if (compiled.error() != null) {
            return "§c" + compiled.error();
        }
        StringBuilder out = new StringBuilder();
        try {
            for (Object part : compiled.parts()) {
                out.append(part instanceof Node node ? text(node.eval()) : (String) part);
            }
        } catch (ScriptError | ArithmeticException | ClassCastException error) {
            return "§c" + error.getMessage();
        }
        return out.toString();
    }

    /** Every variable with what it is right now, for the list in the guide and the HUD file. */
    static Map<String, String> variables() {
        Map<String, String> out = new TreeMap<>();
        for (Map.Entry<String, Supplier<Object>> entry : vars().entrySet()) {
            Object value;
            try {
                value = entry.getValue().get();
            } catch (RuntimeException error) {
                value = null;
            }
            out.put(entry.getKey(), text(value));
        }
        return out;
    }

    // ---- turning text into parts ----

    private static Template compile(String template) {
        List<Object> parts = new ArrayList<>();
        StringBuilder literal = new StringBuilder();
        int i = 0;
        try {
            while (i < template.length()) {
                char c = template.charAt(i);
                if (c == '{' && i + 1 < template.length() && template.charAt(i + 1) == '{') {
                    literal.append('{');
                    i += 2;
                } else if (c == '{') {
                    int end = closing(template, i + 1);
                    if (literal.length() > 0) {
                        parts.add(colors(literal.toString()));
                        literal.setLength(0);
                    }
                    parts.add(new Parser(template.substring(i + 1, end)).parseAll());
                    i = end + 1;
                } else {
                    literal.append(c);
                    i++;
                }
            }
        } catch (ScriptError error) {
            return new Template(List.of(), error.getMessage());
        }
        if (literal.length() > 0) {
            parts.add(colors(literal.toString()));
        }
        return new Template(parts, null);
    }

    /** Where the } that ends this expression is, skipping any inside "strings". */
    private static int closing(String text, int from) {
        boolean quoted = false;
        int depth = 0;
        for (int i = from; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"') {
                quoted = !quoted;
            } else if (!quoted && c == '{') {
                depth++;
            } else if (!quoted && c == '}') {
                if (depth == 0) {
                    return i;
                }
                depth--;
            }
        }
        throw new ScriptError("a { has no }");
    }

    private static String colors(String text) {
        return text.replaceAll("&([0-9a-fk-orA-FK-OR])", "§$1");
    }

    // ---- values ----

    private static String text(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof Double number) {
            double d = number;
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                return "?";
            }
            if (d == Math.rint(d) && Math.abs(d) < 1e15) {
                return String.valueOf((long) d);
            }
            String shown = String.format(Locale.ROOT, "%.2f", d);
            return shown.replaceAll("0+$", "").replaceAll("\\.$", "");
        }
        return String.valueOf(value);
    }

    private static double number(Object value) {
        if (value instanceof Double d) {
            return d;
        }
        if (value instanceof Boolean b) {
            return b ? 1 : 0;
        }
        if (value instanceof String s) {
            try {
                return Double.parseDouble(s.trim());
            } catch (NumberFormatException error) {
                throw new ScriptError("\"" + s + "\" isn't a number");
            }
        }
        throw new ScriptError("nothing to count with");
    }

    private static boolean truth(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Double d) {
            return d != 0;
        }
        if (value instanceof String s) {
            return !s.isEmpty();
        }
        return false;
    }

    private static Object box(Object value) {
        if (value instanceof Number n) {
            return n.doubleValue();
        }
        return value;
    }

    // ---- the expression parser ----

    private static final class Parser {
        private final String src;
        private int pos;

        Parser(String src) {
            this.src = src;
        }

        Node parseAll() {
            Node node = expr();
            skip();
            if (pos < src.length()) {
                throw new ScriptError("didn't understand \"" + src.substring(pos) + "\"");
            }
            return node;
        }

        private void skip() {
            while (pos < src.length() && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }

        private boolean eat(String token) {
            skip();
            if (src.startsWith(token, pos)) {
                boolean word = Character.isLetter(token.charAt(0));
                int after = pos + token.length();
                if (word && after < src.length() && Character.isLetterOrDigit(src.charAt(after))) {
                    return false;
                }
                pos = after;
                return true;
            }
            return false;
        }

        private Node expr() {
            Node condition = or();
            if (eat("?")) {
                Node yes = expr();
                if (!eat(":")) {
                    throw new ScriptError("a ? needs a :");
                }
                Node no = expr();
                return () -> truth(condition.eval()) ? yes.eval() : no.eval();
            }
            return condition;
        }

        private Node or() {
            Node left = and();
            while (eat("||") || eat("or")) {
                Node a = left;
                Node b = and();
                left = () -> truth(a.eval()) || truth(b.eval());
            }
            return left;
        }

        private Node and() {
            Node left = not();
            while (eat("&&") || eat("and")) {
                Node a = left;
                Node b = not();
                left = () -> truth(a.eval()) && truth(b.eval());
            }
            return left;
        }

        private Node not() {
            skip();
            if (src.startsWith("!=", pos)) {
                return compare();
            }
            if (eat("!") || eat("not")) {
                Node inner = not();
                return () -> !truth(inner.eval());
            }
            return compare();
        }

        private Node compare() {
            Node left = add();
            for (String op : new String[] {"==", "!=", "<=", ">=", "<", ">"}) {
                if (eat(op)) {
                    Node a = left;
                    Node b = add();
                    return switch (op) {
                        case "==" -> () -> same(a.eval(), b.eval());
                        case "!=" -> () -> !same(a.eval(), b.eval());
                        case "<=" -> () -> number(a.eval()) <= number(b.eval());
                        case ">=" -> () -> number(a.eval()) >= number(b.eval());
                        case "<" -> () -> number(a.eval()) < number(b.eval());
                        default -> () -> number(a.eval()) > number(b.eval());
                    };
                }
            }
            return left;
        }

        private static boolean same(Object a, Object b) {
            if (a instanceof Double || b instanceof Double) {
                try {
                    return number(a) == number(b);
                } catch (ScriptError error) {
                    return false;
                }
            }
            return text(a).equals(text(b));
        }

        private Node add() {
            Node left = mul();
            while (true) {
                if (eat("+")) {
                    Node a = left;
                    Node b = mul();
                    left = () -> {
                        Object x = a.eval();
                        Object y = b.eval();
                        return x instanceof String || y instanceof String ? text(x) + text(y)
                                : (Object) (number(x) + number(y));
                    };
                } else if (eat("-")) {
                    Node a = left;
                    Node b = mul();
                    left = () -> number(a.eval()) - number(b.eval());
                } else {
                    return left;
                }
            }
        }

        private Node mul() {
            Node left = unary();
            while (true) {
                if (eat("*")) {
                    Node a = left;
                    Node b = unary();
                    left = () -> number(a.eval()) * number(b.eval());
                } else if (eat("/")) {
                    Node a = left;
                    Node b = unary();
                    left = () -> number(a.eval()) / number(b.eval());
                } else if (eat("%")) {
                    Node a = left;
                    Node b = unary();
                    left = () -> number(a.eval()) % number(b.eval());
                } else {
                    return left;
                }
            }
        }

        private Node unary() {
            if (eat("-")) {
                Node inner = unary();
                return () -> -number(inner.eval());
            }
            return primary();
        }

        private Node primary() {
            skip();
            if (pos >= src.length()) {
                throw new ScriptError("something is missing at the end");
            }
            char c = src.charAt(pos);
            if (eat("(")) {
                Node inner = expr();
                if (!eat(")")) {
                    throw new ScriptError("a ( has no )");
                }
                return inner;
            }
            if (c == '"') {
                int end = src.indexOf('"', pos + 1);
                if (end < 0) {
                    throw new ScriptError("a \" has no closing \"");
                }
                String value = colors(src.substring(pos + 1, end));
                pos = end + 1;
                return () -> value;
            }
            if (Character.isDigit(c) || c == '.') {
                int start = pos;
                while (pos < src.length() && (Character.isDigit(src.charAt(pos)) || src.charAt(pos) == '.')) {
                    pos++;
                }
                double value;
                try {
                    value = Double.parseDouble(src.substring(start, pos));
                } catch (NumberFormatException error) {
                    throw new ScriptError("\"" + src.substring(start, pos) + "\" isn't a number");
                }
                return () -> value;
            }
            if (Character.isLetter(c) || c == '_') {
                int start = pos;
                while (pos < src.length() && (Character.isLetterOrDigit(src.charAt(pos)) || src.charAt(pos) == '_'
                        || src.charAt(pos) == '.')) {
                    pos++;
                }
                String name = src.substring(start, pos).toLowerCase(Locale.ROOT);
                switch (name) {
                    case "true" -> {
                        return () -> true;
                    }
                    case "false" -> {
                        return () -> false;
                    }
                    case "null" -> {
                        return () -> null;
                    }
                    default -> {
                    }
                }
                if (eat("(")) {
                    Function<Object[], Object> function = functions().get(name);
                    if (function == null) {
                        throw new ScriptError("no function " + name + "()");
                    }
                    List<Node> args = new ArrayList<>();
                    if (!eat(")")) {
                        do {
                            args.add(expr());
                        } while (eat(","));
                        if (!eat(")")) {
                            throw new ScriptError(name + "( has no )");
                        }
                    }
                    Node[] list = args.toArray(new Node[0]);
                    return () -> {
                        Object[] values = new Object[list.length];
                        for (int i = 0; i < list.length; i++) {
                            values[i] = list[i].eval();
                        }
                        return box(function.apply(values));
                    };
                }
                Supplier<Object> variable = vars().get(name);
                if (variable == null) {
                    throw new ScriptError("no variable " + name);
                }
                return () -> {
                    try {
                        return box(variable.get());
                    } catch (NullPointerException outsideWorld) {
                        return null; // not in a world yet
                    }
                };
            }
            throw new ScriptError("didn't understand \"" + src.substring(pos) + "\"");
        }
    }

    // ---- functions ----

    private static Object arg(Object[] args, int i, String function) {
        if (i >= args.length) {
            throw new ScriptError(function + "() needs more values");
        }
        return args[i];
    }

    private static Map<String, Function<Object[], Object>> functions() {
        if (FUNCTIONS.isEmpty()) {
            synchronized (FUNCTIONS) {
                if (FUNCTIONS.isEmpty()) {
                    FUNCTIONS.put("round", a -> {
                        double x = number(arg(a, 0, "round"));
                        if (a.length < 2) {
                            return (double) Math.round(x);
                        }
                        double scale = Math.pow(10, number(a[1]));
                        return Math.round(x * scale) / scale;
                    });
                    FUNCTIONS.put("floor", a -> Math.floor(number(arg(a, 0, "floor"))));
                    FUNCTIONS.put("ceil", a -> Math.ceil(number(arg(a, 0, "ceil"))));
                    FUNCTIONS.put("abs", a -> Math.abs(number(arg(a, 0, "abs"))));
                    FUNCTIONS.put("sqrt", a -> Math.sqrt(number(arg(a, 0, "sqrt"))));
                    FUNCTIONS.put("min", a -> Math.min(number(arg(a, 0, "min")), number(arg(a, 1, "min"))));
                    FUNCTIONS.put("max", a -> Math.max(number(arg(a, 0, "max")), number(arg(a, 1, "max"))));
                    FUNCTIONS.put("upper", a -> text(arg(a, 0, "upper")).toUpperCase(Locale.ROOT));
                    FUNCTIONS.put("lower", a -> text(arg(a, 0, "lower")).toLowerCase(Locale.ROOT));
                    FUNCTIONS.put("len", a -> (double) text(arg(a, 0, "len")).length());
                    FUNCTIONS.put("pad", a -> {
                        String s = text(arg(a, 0, "pad"));
                        int width = (int) number(arg(a, 1, "pad"));
                        return s.length() >= width ? s : " ".repeat(width - s.length()) + s;
                    });
                }
            }
        }
        return FUNCTIONS;
    }

    // ---- variables ----

    private static Map<String, Supplier<Object>> vars() {
        if (VARS.isEmpty()) {
            synchronized (VARS) {
                if (VARS.isEmpty()) {
                    register();
                }
            }
        }
        return VARS;
    }

    private static LocalPlayer me() {
        return Minecraft.getInstance().player;
    }

    private static void register() {
        Minecraft mc = Minecraft.getInstance();
        VARS.put("player.name", () -> me().getName().getString());
        VARS.put("player.x", () -> me().getX());
        VARS.put("player.y", () -> me().getY());
        VARS.put("player.z", () -> me().getZ());
        VARS.put("player.nether_x", () -> inNether() ? me().getX() : me().getX() / 8);
        VARS.put("player.nether_z", () -> inNether() ? me().getZ() : me().getZ() / 8);
        VARS.put("player.overworld_x", () -> inNether() ? me().getX() * 8 : me().getX());
        VARS.put("player.overworld_z", () -> inNether() ? me().getZ() * 8 : me().getZ());
        VARS.put("player.yaw", () -> (double) net.minecraft.util.Mth.wrapDegrees(me().getYRot()));
        VARS.put("player.pitch", () -> (double) me().getXRot());
        VARS.put("player.facing", () -> me().getDirection().getName());
        VARS.put("player.health", () -> (double) me().getHealth());
        VARS.put("player.max_health", () -> (double) me().getMaxHealth());
        VARS.put("player.absorption", () -> (double) me().getAbsorptionAmount());
        VARS.put("player.hunger", () -> (double) me().getFoodData().getFoodLevel());
        VARS.put("player.saturation", () -> (double) me().getFoodData().getSaturationLevel());
        VARS.put("player.armor", () -> (double) me().getArmorValue());
        VARS.put("player.xp_level", () -> (double) me().experienceLevel);
        VARS.put("player.speed", () -> Math.hypot(me().getDeltaMovement().x, me().getDeltaMovement().z) * 20);
        VARS.put("player.on_ground", () -> me().onGround());
        VARS.put("player.sprinting", () -> me().isSprinting());
        VARS.put("player.sneaking", () -> me().isShiftKeyDown());
        VARS.put("player.held", () -> me().getMainHandItem().isEmpty() ? ""
                : me().getMainHandItem().getHoverName().getString());
        VARS.put("player.held_count", () -> (double) me().getMainHandItem().getCount());
        VARS.put("player.distance_from_spawn", () -> Math.hypot(me().getX(), me().getZ()));
        VARS.put("world.dimension", () -> mc.level.dimension().identifier().getPath());
        VARS.put("world.biome", () -> {
            String name = mc.level.getBiome(me().blockPosition()).getRegisteredName();
            return name.substring(name.indexOf(':') + 1);
        });
        VARS.put("world.time", () -> {
            long ticks = Math.floorMod(mc.level.getOverworldClockTime() + 6000, 24000);
            return String.format(Locale.ROOT, "%02d:%02d", ticks / 1000, ticks % 1000 * 60 / 1000);
        });
        VARS.put("world.day", () -> (double) (mc.level.getOverworldClockTime() / 24000));
        VARS.put("world.raining", () -> mc.level.isRaining());
        VARS.put("world.thundering", () -> mc.level.isThundering());
        VARS.put("server.name", () -> Settings.currentServer(mc));
        VARS.put("server.players", () -> mc.getConnection() == null ? 0.0
                : (double) mc.getConnection().getOnlinePlayers().size());
        VARS.put("server.ping", () -> {
            PlayerInfo info = mc.getConnection() == null ? null : mc.getConnection().getPlayerInfo(me().getUUID());
            return info == null ? 0.0 : (double) info.getLatency();
        });
        VARS.put("server.combat", () -> Settings.combatAllowed(mc));
        VARS.put("fps", () -> (double) mc.getFps());
        VARS.put("time", () -> LocalTime.now().format(CLOCK));
        VARS.put("date", () -> LocalDate.now().toString());
        VARS.put("uranium.version", () -> Starscript.class.getPackageName().replace("app.", ""));
        VARS.put("uranium.modules_on", () -> {
            int on = 0;
            for (Modules.Category category : Modules.categories(mc)) {
                for (Modules.Module module : category.modules()) {
                    on += module.on().getAsBoolean() ? 1 : 0;
                }
            }
            return (double) on;
        });
        VARS.put("atlas.chunks", () -> (double) WorldAtlas.chunksHere());
        VARS.put("atlas.players_seen", () -> (double) WorldAtlas.playersSeenHere());
        VARS.put("macro.running", () -> Macros.running());
    }

    private static boolean inNether() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level != null && mc.level.dimension().identifier().getPath().equals("the_nether");
    }
}
