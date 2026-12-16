package app;

import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * Type what Block Search (or Entity Search) looks for. Enter or Done saves, Escape goes
 * back without saving.
 */
public final class BlockSearchScreen extends Screen {
    private final String kind;
    private final String example;
    private final Supplier<String> current;
    private final Consumer<String> save;
    private final ToIntFunction<String> count;
    private EditBox box;
    private String typed;
    private int matches = -1;

    public BlockSearchScreen() {
        this("Block Search", "block", "diamond_ore, ancient debris, spawner", BlockSearch::query,
                BlockSearch::setQuery, text -> BlockSearch.parse(text).size());
    }

    BlockSearchScreen(String title, String kind, String example, Supplier<String> current, Consumer<String> save,
            ToIntFunction<String> count) {
        super(Component.literal(title));
        this.kind = kind;
        this.example = example;
        this.current = current;
        this.save = save;
        this.count = count;
        this.typed = current.get();
    }

    @Override
    protected void init() {
        int center = width / 2;
        int y = height / 2 - 20;
        box = new EditBox(font, center - 150, y, 300, 20, Component.literal("Search"));
        box.setMaxLength(400);
        box.setValue(typed);
        box.setHint(Component.literal(example));
        box.setResponder(text -> {
            typed = text;
            matches = -1;
        });
        addRenderableWidget(box);
        addRenderableWidget(Button.builder(Component.literal("Done"), button -> save())
                .bounds(center - 152, y + 46, 148, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Cancel"), button -> back())
                .bounds(center + 4, y + 46, 148, 20).build());
        setInitialFocus(box);
    }

    private void save() {
        save.accept(typed);
        Settings.save(Minecraft.getInstance());
        back();
    }

    private void back() {
        Mc.setScreen(Minecraft.getInstance(), new ClickGuiScreen());
    }

    @Override
    public void onClose() {
        back();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER) {
            save();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        if (matches < 0) {
            matches = count.applyAsInt(typed);
        }
        int center = width / 2;
        int y = height / 2 - 20;
        graphics.centeredText(font, "Which " + kind + "s? Separate them with commas.", center, y - 14, 0xFFFFFFFF);
        String hint = typed.isBlank() ? "" : matches == 0 ? "Nothing has that name"
                : matches + " " + kind + " type" + (matches == 1 ? "" : "s") + " match";
        graphics.centeredText(font, hint, center, y + 28, matches == 0 ? 0xFFFF5555 : 0xFF55FF55);
    }
}
