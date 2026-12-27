package com.electroradar.client.dock;

import com.electroradar.radar.dock.CardOpenPayload;
import com.electroradar.radar.dock.CardSavePayload;
import com.electroradar.radar.dock.RadarFilterCardItem;
import com.electroradar.radar.dock.TargetCategoryMask;
import com.electroradar.radar.network.TargetCategory;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.network.PacketDistributor;

/** Экран настройки карт наведения и отображения: категории и режим белого/чёрного списка. */
public final class CategoryCardScreen extends Screen {
    private static final int MAX_PANEL_WIDTH = 320;
    private final CardOpenPayload snapshot;
    private final List<TargetCategory> categories;
    private final List<Button> categoryButtons = new ArrayList<>();
    private int panelWidth;
    private int mask;
    private boolean whitelist;
    private boolean stateSaved;
    private int left;
    private int top;
    private int panelHeight;
    private Button blacklistButton;
    private Button whitelistButton;

    public CategoryCardScreen(CardOpenPayload snapshot) {
        super(Component.translatable(snapshot.kind() == RadarFilterCardItem.Kind.DISPLAY
                ? "screen.electroradar.display_card"
                : "screen.electroradar.targeting_card"));
        this.snapshot = snapshot;
        this.categories = snapshot.kind() == RadarFilterCardItem.Kind.DISPLAY
                ? TargetCategoryMask.DISPLAY_CATEGORIES
                : TargetCategoryMask.TARGETING_CATEGORIES;
        this.mask = snapshot.kind() == RadarFilterCardItem.Kind.DISPLAY
                ? TargetCategoryMask.sanitizeDisplay(snapshot.mask())
                : TargetCategoryMask.sanitizeTargeting(snapshot.mask());
        this.whitelist = snapshot.whitelist();
    }

    @Override
    protected void init() {
        int rows = (this.categories.size() + 1) / 2;
        this.panelHeight = 126 + rows * 24;
        this.panelWidth = Math.min(MAX_PANEL_WIDTH, Math.max(220, this.width - 16));
        this.left = (this.width - this.panelWidth) / 2;
        this.top = Math.max(8, (this.height - this.panelHeight) / 2);
        int gap = 8;
        int modeWidth = (this.panelWidth - 32 - gap) / 2;
        this.blacklistButton = Button.builder(Component.empty(), button -> {
            this.whitelist = false;
            refreshLabels();
        }).bounds(this.left + 16, this.top + 26, modeWidth, 20).build();
        this.whitelistButton = Button.builder(Component.empty(), button -> {
            this.whitelist = true;
            refreshLabels();
        }).bounds(this.left + 16 + modeWidth + gap, this.top + 26, modeWidth, 20).build();
        addRenderableWidget(this.blacklistButton);
        addRenderableWidget(this.whitelistButton);
        this.categoryButtons.clear();
        int columnGap = Math.min(8, Math.max(0, this.panelWidth - 32 - 2 * 142));
        int columnWidth = Math.max(60, (this.panelWidth - 32 - columnGap) / 2);
        for (int i = 0; i < this.categories.size(); i++) {
            TargetCategory category = this.categories.get(i);
            int column = i % 2;
            int row = i / 2;
            Button button = Button.builder(Component.empty(), pressed -> {
                this.mask ^= TargetCategoryMask.bit(category);
                refreshLabels();
            }).bounds(this.left + 16 + column * (columnWidth + columnGap),
                    this.top + 56 + row * 24, columnWidth, 20).build();
            this.categoryButtons.add(button);
            addRenderableWidget(button);
        }
        int buttonWidth = Math.min(84, Math.max(54, this.panelWidth / 4));
        int saveX = this.left + this.panelWidth - 16 - buttonWidth;
        int buttonsY = this.top + this.panelHeight - 30;
        addRenderableWidget(Button.builder(Component.translatable("screen.electroradar.card.save"),
                button -> saveAndClose()).bounds(saveX, buttonsY, buttonWidth, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("screen.electroradar.card.cancel"),
                button -> cancelAndClose()).bounds(saveX - gap - buttonWidth, buttonsY, buttonWidth, 20).build());
        refreshLabels();
    }

    private void refreshLabels() {
        this.blacklistButton.setMessage(modeLabel(false, "screen.electroradar.card.blacklist"));
        this.whitelistButton.setMessage(modeLabel(true, "screen.electroradar.card.whitelist"));
        for (int i = 0; i < this.categoryButtons.size(); i++) {
            TargetCategory category = this.categories.get(i);
            boolean enabled = TargetCategoryMask.enabled(this.mask, category);
            this.categoryButtons.get(i).setMessage(Component.literal(enabled ? "[x] " : "[ ] ")
                    .append(Component.translatable(TargetCategoryMask.translationKey(category))));
        }
    }

    private Component modeLabel(boolean selected, String key) {
        return Component.literal((this.whitelist == selected ? "\u25cf " : "  "))
                .append(Component.translatable(key));
    }

    private String modeHintKey() {
        boolean display = this.snapshot.kind() == RadarFilterCardItem.Kind.DISPLAY;
        String card = display ? "display" : "targeting";
        return "screen.electroradar.card.hint." + card + (this.whitelist ? ".whitelist" : ".blacklist");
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
        graphics.drawCenteredString(this.font, this.title, this.left + this.panelWidth / 2, this.top + 8, 0xFFFFFFFF);
        List<FormattedCharSequence> hint = this.font.split(Component.translatable(modeHintKey()), this.panelWidth - 32);
        int hintY = this.top + this.panelHeight - 58;
        for (int i = 0; i < Math.min(2, hint.size()); i++) {
            graphics.drawString(this.font, hint.get(i), this.left + 16, hintY + i * 10, 0xFFC8CDD6, false);
        }
        // Draw widgets after the panel so buttons stay visible above the fill.
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) {
            refreshLabels();
            return true;
        }
        return false;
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
        PacketDistributor.sendToServer(new CardSavePayload(this.snapshot.hand(), this.snapshot.kind(),
                this.mask, this.whitelist, this.snapshot.fingerprint(), List.of(), List.of()));
    }
}
