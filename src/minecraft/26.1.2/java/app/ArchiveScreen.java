package app;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Archive search: type words, see every sign, book and stored item that has them. */
public final class ArchiveScreen extends Screen {
    private static final int LIMIT = 300;
    private static final int ROW = 11;
    private static String lastQuery = "";
    private EditBox box;
    private List<String> results = List.of();
    private int scroll;

    public ArchiveScreen() {
        super(Component.literal("Archive"));
    }

    @Override
    protected void init() {
        box = new EditBox(font, width / 2 - 150, 24, 300, 20, Component.literal("Search"));
        box.setMaxLength(100);
        box.setValue(lastQuery);
        box.setHint(Component.literal("totem, shulker, a player's name, words from a sign..."));
        box.setResponder(text -> {
            lastQuery = text;
            results = Archive.search(text, LIMIT);
            scroll = 0;
        });
        addRenderableWidget(box);
        setInitialFocus(box);
        results = Archive.search(lastQuery, LIMIT);
    }

    @Override
    public void onClose() {
        Mc.setScreen(Minecraft.getInstance(), new ClickGuiScreen());
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int visible = Math.max(1, (height - 64) / ROW);
        scroll = Math.max(0, Math.min(Math.max(0, results.size() - visible), scroll - (int) Math.signum(scrollY) * 3));
        return true;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xE60C0C0E);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        graphics.centeredText(font, Archive.label().replace("Search (", "Archive (").replace("Search the archive", "Archive"),
                width / 2, 10, 0xFFC77DFF);
        int y = 52;
        int visible = Math.max(1, (height - 64) / ROW);
        if (results.isEmpty()) {
            String hint = lastQuery.isBlank() ? "Type to search signs, books and every container you've opened."
                    : "Nothing found. Containers count once you've opened them.";
            graphics.centeredText(font, hint, width / 2, y + 6, 0xFF8A8A99);
            return;
        }
        for (int i = scroll; i < Math.min(results.size(), scroll + visible); i++) {
            String line = results.get(i);
            int max = width - 24;
            if (font.width(line) > max) {
                line = font.plainSubstrByWidth(line, max - font.width("...")) + "...";
            }
            graphics.text(font, line, 12, y, 0xFFE6E6F0, false);
            y += ROW;
        }
        if (results.size() > visible) {
            graphics.text(font, (scroll + 1) + "-" + Math.min(results.size(), scroll + visible) + " of " + results.size()
                    + (results.size() >= LIMIT ? "+" : "") + "  (scroll)", 12, height - 12, 0xFF8A8A99, false);
        }
    }
}
