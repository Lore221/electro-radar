package com.electroradar.client.dock;

import com.electroradar.radar.dock.CardOpenPayload;
import com.electroradar.radar.dock.CardSavePayload;
import com.electroradar.radar.dock.LogicDockPolicy;
import com.electroradar.radar.dock.RadarFilterCardItem;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.network.PacketDistributor;

/** Адаптивный экран карты допуска: режим, списки игроков и движущихся структур, поиск игроков онлайн. */
public final class AllowlistCardScreen extends Screen {
    private static final int MAX_PANEL_WIDTH = 420;
    private static final int MAX_PANEL_HEIGHT = 290;
    private static final int LINE_HEIGHT = 11;
    private static final int MARGIN = 12;

    private final CardOpenPayload snapshot;
    private final List<String> onlinePlayers;
    private final ArrayList<String> players;
    private final ArrayList<String> structures;
    private final List<int[]> onlineHitboxes = new ArrayList<>();
    private final List<String> onlineShown = new ArrayList<>();
    private EditBox playerBox;
    private EditBox structureBox;
    private EditBox onlineSearch;
    private Button blacklistButton;
    private Button whitelistButton;
    private boolean whitelist;
    private boolean stateSaved;
    private int left;
    private int top;
    private int panelWidth;
    private int panelHeight;
    private int colWidth;
    private int playerColX;
    private int structureColX;
    private int listTop;
    private int listHeight;
    private int onlineTop;
    private int onlineHeight;
    private int playerScroll;
    private int structureScroll;
    private int onlineScroll;
    private int onlineMaxScroll;

    public AllowlistCardScreen(CardOpenPayload snapshot) {
        super(Component.translatable("screen.electroradar.allowlist_card"));
        this.snapshot = snapshot;
        this.onlinePlayers = List.copyOf(snapshot.onlinePlayers());
        this.players = new ArrayList<>(snapshot.players());
        this.structures = new ArrayList<>(snapshot.structures());
        this.whitelist = snapshot.whitelist();
    }

    @Override
    protected void init() {
        this.panelWidth = Math.min(MAX_PANEL_WIDTH, Math.max(240, this.width - 16));
        this.panelHeight = Math.min(MAX_PANEL_HEIGHT, Math.max(180, this.height - 16));
        this.left = (this.width - this.panelWidth) / 2;
        this.top = Math.max(8, (this.height - this.panelHeight) / 2);

        int modeY = this.top + 22;
        int modeGap = 8;
        int modeWidth = (this.panelWidth - MARGIN * 2 - modeGap) / 2;
        this.blacklistButton = Button.builder(Component.empty(), button -> {
            this.whitelist = false;
            refreshLabels();
        }).bounds(this.left + MARGIN, modeY, modeWidth, 18).build();
        this.whitelistButton = Button.builder(Component.empty(), button -> {
            this.whitelist = true;
            refreshLabels();
        }).bounds(this.left + MARGIN + modeWidth + modeGap, modeY, modeWidth, 18).build();
        addRenderableWidget(this.blacklistButton);
        addRenderableWidget(this.whitelistButton);

        int colGap = MARGIN;
        this.colWidth = Math.max(80, (this.panelWidth - MARGIN * 2 - colGap) / 2);
        this.playerColX = this.left + MARGIN;
        this.structureColX = this.left + MARGIN + this.colWidth + colGap;
        int labelsY = this.top + 62;
        int inputsY = labelsY + 10;
        int addWidth = Math.max(32, Math.min(44, this.colWidth / 3));
        this.playerBox = new EditBox(this.font, this.playerColX, inputsY,
                Math.max(24, this.colWidth - addWidth - 4), 16,
                Component.translatable("screen.electroradar.card.players"));
        this.playerBox.setMaxLength(LogicDockPolicy.MAX_NAME_LENGTH);
        this.playerBox.setHint(Component.translatable("screen.electroradar.card.name_hint"));
        addRenderableWidget(this.playerBox);
        this.structureBox = new EditBox(this.font, this.structureColX, inputsY,
                Math.max(24, this.colWidth - addWidth - 4), 16,
                Component.translatable("screen.electroradar.card.structures"));
        this.structureBox.setMaxLength(LogicDockPolicy.MAX_NAME_LENGTH);
        this.structureBox.setHint(Component.translatable("screen.electroradar.card.name_hint"));
        addRenderableWidget(this.structureBox);
        addRenderableWidget(Button.builder(Component.translatable("screen.electroradar.card.add"),
                        button -> addPlayer(this.playerBox.getValue()))
                .bounds(this.playerColX + this.colWidth - addWidth, inputsY - 1, addWidth, 18).build());
        addRenderableWidget(Button.builder(Component.translatable("screen.electroradar.card.add"),
                        button -> addStructure(this.structureBox.getValue()))
                .bounds(this.structureColX + this.colWidth - addWidth, inputsY - 1, addWidth, 18).build());

        this.listTop = inputsY + 22;
        int buttonsY = this.top + this.panelHeight - 24;
        this.onlineHeight = Math.max(28, Math.min(58, this.panelHeight / 4));
        this.onlineTop = buttonsY - 6 - this.onlineHeight;
        this.listHeight = Math.max(LINE_HEIGHT, this.onlineTop - this.listTop - 4);
        int searchWidth = Math.max(70, Math.min(140, this.panelWidth / 3));
        this.onlineSearch = new EditBox(this.font,
                this.left + this.panelWidth - MARGIN - searchWidth, this.onlineTop - 3, searchWidth, 14,
                Component.translatable("screen.electroradar.card.search_online"));
        this.onlineSearch.setMaxLength(LogicDockPolicy.MAX_NAME_LENGTH);
        this.onlineSearch.setHint(Component.translatable("screen.electroradar.card.search_online"));
        this.onlineSearch.setResponder(value -> this.onlineScroll = 0);
        addRenderableWidget(this.onlineSearch);

        int buttonWidth = Math.min(82, Math.max(54, this.panelWidth / 4));
        int saveX = this.left + this.panelWidth - MARGIN - buttonWidth;
        addRenderableWidget(Button.builder(Component.translatable("screen.electroradar.card.save"),
                button -> saveAndClose()).bounds(saveX, buttonsY, buttonWidth, 18).build());
        addRenderableWidget(Button.builder(Component.translatable("screen.electroradar.card.cancel"),
                button -> cancelAndClose()).bounds(saveX - 6 - buttonWidth, buttonsY, buttonWidth, 18).build());
        refreshLabels();
        clampScroll();
    }

    private void refreshLabels() {
        this.blacklistButton.setMessage(Component.literal((this.whitelist ? "  " : "\u25cf "))
                .append(Component.translatable("screen.electroradar.card.blacklist")));
        this.whitelistButton.setMessage(Component.literal((this.whitelist ? "\u25cf " : "  "))
                .append(Component.translatable("screen.electroradar.card.whitelist")));
    }

    private void addPlayer(String raw) {
        addName(this.players, raw);
        this.playerBox.setValue("");
        clampScroll();
    }

    private void addStructure(String raw) {
        addName(this.structures, raw);
        this.structureBox.setValue("");
        clampScroll();
    }

    private static void addName(List<String> list, String raw) {
        String name = LogicDockPolicy.sanitizeName(raw);
        if (name.isEmpty() || list.size() >= RadarFilterCardItem.MAX_NAMES) return;
        String lower = name.toLowerCase(Locale.ROOT);
        for (String existing : list) {
            if (existing.toLowerCase(Locale.ROOT).equals(lower)) return;
        }
        list.add(name);
    }

    private void clampScroll() {
        this.playerScroll = Math.max(0, Math.min(this.playerScroll,
                Math.max(0, this.players.size() - visibleLines())));
        this.structureScroll = Math.max(0, Math.min(this.structureScroll,
                Math.max(0, this.structures.size() - visibleLines())));
        this.onlineScroll = Math.max(0, Math.min(this.onlineScroll, this.onlineMaxScroll));
    }

    private int visibleLines() {
        return Math.max(1, this.listHeight / LINE_HEIGHT);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, this.width, this.height, 0x99000000);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(this.left - 2, this.top - 2, this.left + this.panelWidth + 2,
                this.top + this.panelHeight + 2, 0xFF2B3038);
        graphics.fill(this.left, this.top, this.left + this.panelWidth, this.top + this.panelHeight, 0xFF3B414C);
        graphics.drawCenteredString(this.font, this.title, this.left + this.panelWidth / 2, this.top + 7, 0xFFFFFFFF);
        List<FormattedCharSequence> hint = this.font.split(Component.translatable(this.whitelist
                ? "screen.electroradar.card.hint.allowlist.whitelist"
                : "screen.electroradar.card.hint.allowlist.blacklist"), this.panelWidth - 2 * MARGIN);
        for (int i = 0; i < Math.min(2, hint.size()); i++) {
            graphics.drawString(this.font, hint.get(i), this.left + MARGIN, this.top + 43 + i * 10,
                    0xFFC8CDD6, false);
        }
        graphics.drawString(this.font, Component.translatable("screen.electroradar.card.players"),
                this.playerColX, this.top + 62, 0xFFE2E6EE, false);
        graphics.drawString(this.font, Component.translatable("screen.electroradar.card.structures"),
                this.structureColX, this.top + 62, 0xFFE2E6EE, false);
        drawList(graphics, this.players, this.playerScroll, this.playerColX, mouseX, mouseY);
        drawList(graphics, this.structures, this.structureScroll, this.structureColX, mouseX, mouseY);
        drawOnlinePlayers(graphics, mouseX, mouseY);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void drawList(GuiGraphics graphics, List<String> entries, int scroll, int x,
                          int mouseX, int mouseY) {
        int visible = visibleLines();
        if (entries.isEmpty()) {
            graphics.drawString(this.font, Component.translatable("screen.electroradar.card.empty_list")
                    .withStyle(ChatFormatting.DARK_GRAY), x + 2, this.listTop + 2, 0xFF8A919C, false);
            return;
        }
        for (int row = 0; row < visible && scroll + row < entries.size(); row++) {
            int index = scroll + row;
            int lineY = this.listTop + row * LINE_HEIGHT;
            boolean hovered = mouseX >= x && mouseX < x + this.colWidth
                    && mouseY >= lineY && mouseY < lineY + LINE_HEIGHT;
            String name = entries.get(index);
            int color = hovered ? 0xFFFF8A80 : 0xFFE2E6EE;
            int removeX = x + this.colWidth - 10;
            graphics.drawString(this.font, this.font.plainSubstrByWidth(name, Math.max(8, removeX - x - 4)),
                    x + 2, lineY, color, false);
            graphics.drawString(this.font, "x", removeX, lineY, hovered ? 0xFFFF8A80 : 0xFF8A919C, false);
        }
    }

    private void drawOnlinePlayers(GuiGraphics graphics, int mouseX, int mouseY) {
        this.onlineHitboxes.clear();
        this.onlineShown.clear();
        graphics.drawString(this.font, Component.translatable("screen.electroradar.card.online_players"),
                this.left + MARGIN, this.onlineTop, 0xFFE2E6EE, false);
        String query = this.onlineSearch == null ? "" : this.onlineSearch.getValue().trim().toLowerCase(Locale.ROOT);
        List<String> filtered = new ArrayList<>();
        for (String name : this.onlinePlayers) {
            if (query.isEmpty() || name.toLowerCase(Locale.ROOT).contains(query)) filtered.add(name);
        }
        int areaLeft = this.left + MARGIN;
        int areaRight = this.left + this.panelWidth - MARGIN;
        int available = Math.max(20, areaRight - areaLeft);
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        int rowWidth = 0;
        for (String name : filtered) {
            int chipWidth = this.font.width("+" + name) + 4;
            if (!row.isEmpty() && rowWidth + chipWidth > available) {
                rows.add(row);
                row = new ArrayList<>();
                rowWidth = 0;
            }
            row.add(name);
            rowWidth += chipWidth;
        }
        if (!row.isEmpty()) rows.add(row);
        int chipsTop = this.onlineTop + 12;
        int chipsBottom = this.top + this.panelHeight - 28;
        int maxRows = Math.max(1, Math.max(0, chipsBottom - chipsTop) / LINE_HEIGHT);
        this.onlineMaxScroll = Math.max(0, rows.size() - maxRows);
        this.onlineScroll = Math.max(0, Math.min(this.onlineScroll, this.onlineMaxScroll));
        for (int rowIndex = this.onlineScroll;
             rowIndex < rows.size() && rowIndex < this.onlineScroll + maxRows; rowIndex++) {
            int y = chipsTop + (rowIndex - this.onlineScroll) * LINE_HEIGHT;
            int x = areaLeft;
            for (String name : rows.get(rowIndex)) {
                String label = "+" + name;
                int width = this.font.width(label) + 4;
                boolean hovered = mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + LINE_HEIGHT;
                graphics.drawString(this.font, label, x, y, hovered ? 0xFF9BE28F : 0xFF7FBF76, false);
                this.onlineShown.add(name);
                this.onlineHitboxes.add(new int[]{x, y, width});
                x += width + 4;
            }
        }
    }

    private void removeAt(List<String> entries, int index) {
        if (index < 0 || index >= entries.size()) return;
        entries.remove(index);
        clampScroll();
    }

    private int listHit(List<String> entries, int scroll, int x, double mouseX, double mouseY) {
        if (mouseX < x || mouseX >= x + this.colWidth
                || mouseY < this.listTop || mouseY >= this.listTop + this.listHeight) return -1;
        int row = (int) ((mouseY - this.listTop) / LINE_HEIGHT);
        int index = scroll + row;
        return index >= 0 && index < entries.size() ? index : -1;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            int playerHit = listHit(this.players, this.playerScroll, this.playerColX, mouseX, mouseY);
            if (playerHit >= 0) {
                removeAt(this.players, playerHit);
                return true;
            }
            int structureHit = listHit(this.structures, this.structureScroll, this.structureColX, mouseX, mouseY);
            if (structureHit >= 0) {
                removeAt(this.structures, structureHit);
                return true;
            }
            for (int i = 0; i < this.onlineHitboxes.size() && i < this.onlineShown.size(); i++) {
                int[] box = this.onlineHitboxes.get(i);
                if (mouseX >= box[0] && mouseX < box[0] + box[2]
                        && mouseY >= box[1] && mouseY < box[1] + LINE_HEIGHT) {
                    addPlayer(this.onlineShown.get(i));
                    return true;
                }
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (mouseX >= this.playerColX && mouseX < this.playerColX + this.colWidth
                && mouseY >= this.listTop && mouseY < this.listTop + this.listHeight) {
            this.playerScroll = scrollList(this.players, this.playerScroll, scrollY);
            return true;
        }
        if (mouseX >= this.structureColX && mouseX < this.structureColX + this.colWidth
                && mouseY >= this.listTop && mouseY < this.listTop + this.listHeight) {
            this.structureScroll = scrollList(this.structures, this.structureScroll, scrollY);
            return true;
        }
        if (mouseX >= this.left + MARGIN && mouseX < this.left + this.panelWidth - MARGIN
                && mouseY >= this.onlineTop && mouseY < this.top + this.panelHeight - 24) {
            int delta = scrollY < 0 ? 1 : scrollY > 0 ? -1 : 0;
            this.onlineScroll = Math.max(0, Math.min(this.onlineMaxScroll, this.onlineScroll + delta));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private int scrollList(List<String> entries, int current, double scrollY) {
        int max = Math.max(0, entries.size() - visibleLines());
        int next = current + (scrollY < 0 ? 1 : scrollY > 0 ? -1 : 0);
        return Math.max(0, Math.min(max, next));
    }

    private void saveAndClose() {
        saveState();
        if (this.minecraft != null) this.minecraft.setScreen(null);
    }

    private void cancelAndClose() {
        if (this.minecraft != null) this.minecraft.setScreen(null);
    }

    @Override
    public void onClose() {
        // Escape/закрытие экрана отменяет правки: сохранение выполняется только кнопкой Save.
        if (this.minecraft != null) this.minecraft.setScreen(null);
    }

    private void saveState() {
        if (this.stateSaved) return;
        this.stateSaved = true;
        PacketDistributor.sendToServer(new CardSavePayload(this.snapshot.hand(),
                RadarFilterCardItem.Kind.ALLOWLIST, 0, this.whitelist, this.snapshot.fingerprint(),
                RadarFilterCardItem.sanitizeNames(this.players),
                RadarFilterCardItem.sanitizeNames(this.structures)));
    }
}
