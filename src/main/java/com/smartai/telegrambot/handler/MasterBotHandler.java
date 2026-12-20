package com.smartai.telegrambot.handler;

import static com.smartai.telegrambot.constants.TelegramConstants.BOT_TOKEN;

import com.smartai.telegrambot.config.TelegramProperties;
import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.feature.FeatureConversations;
import com.smartai.telegrambot.persistence.*;
import com.smartai.telegrambot.service.*;
import java.net.URI;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

@Component
@Profile("database")
public class MasterBotHandler {
    private static final Pattern ACTION =
            Pattern.compile("m:([a-z]+):([0-9]{1,19}):([0-9]{1,8})(?::([0-9a-f]{1,19}))?");
    private final TelegramApiService api;
    private final TelegramKeyboardService keyboard;
    private final FeatureConversations conversations;
    private final BotOwnerRepository owners;
    private final BotRepository bots;
    private final FeatureRepository catalog;
    private final BotFeatureService features;
    private final BotEditService edits;
    private final BotManagementService management;
    private final String registrationUrl;

    public MasterBotHandler(
            TelegramApiService api,
            TelegramKeyboardService keyboard,
            FeatureConversations conversations,
            BotOwnerRepository owners,
            BotRepository bots,
            FeatureRepository catalog,
            BotFeatureService features,
            BotManagementService management,
            BotEditService edits,
            TelegramProperties properties,
            @Value("${bot.registration.url:}") String registrationUrl) {
        this.api = api;
        this.keyboard = keyboard;
        this.conversations = conversations;
        this.owners = owners;
        this.bots = bots;
        this.catalog = catalog;
        this.features = features;
        this.management = management;
        this.edits = edits;
        String webhook = properties.getWebhook().getUrl();
        this.registrationUrl =
                registrationUrl.isBlank() && webhook != null && webhook.startsWith("https://")
                        ? URI.create(webhook).resolve("/api/bots/registrations/new").toString()
                        : registrationUrl;
    }

    public void handle(BotContext master, Message message, CallbackQuery callback) {
        var sender = callback == null ? message.from() : callback.from();
        if (master.type() != BotType.MASTER
                || !master.enabled()
                || sender == null
                || sender.id() == null
                || !sender.id().equals(message.chat().id())
                || !"private".equals(message.chat().type())) return;
        long actor = sender.id();
        if (!owners.existsByTelegramUserIdAndStatus(actor, Status.ACTIVE)) {
            send(master, actor, "An active owner account is required.", null);
            return;
        }
        try {
            if (callback != null) {
                String data = callback.data();
                if (data == null || data.length() > 64 || !ACTION.matcher(data).matches()) return;
                String pending = conversations.takeReply(master.id(), actor, actor);
                route(master, actor, data, pending);
            } else message(master, actor, message);
        } catch (SecurityException | IllegalArgumentException e) {
            home(master, actor, "That selection is unavailable.");
        } catch (IllegalStateException | WebhookConfirmationRequired e) {
            home(
                    master,
                    actor,
                    "The operation is unavailable. Check registration, webhook ownership and bot status.");
        } catch (BotEditService.SyncFailed e) {
            home(
                    master,
                    actor,
                    "Saved locally. Telegram synchronization failed. Retry the setting or restart the bot to refresh commands.");
        } catch (TelegramApiException e) {
            if ("sendMessage".equals(e.getOperation())) throw e;
            home(
                    master,
                    actor,
                    "Telegram could not complete the request. Check My Bots before retrying.");
        }
    }

    private void message(BotContext master, long actor, Message message) {
        String text = message.text() == null ? "" : message.text().strip();
        if (BOT_TOKEN.matcher(text).find()) {
            if (message.messageId() != null) {
                try {
                    api.deleteMessage(master, actor, message.messageId());
                } catch (TelegramApiException e) {
                    send(master, actor, "Please delete your last message.", null);
                }
            }
            conversations.takeReply(master.id(), actor, actor);
            home(
                    master,
                    actor,
                    "Never send a token in chat. Revoke it in @BotFather and use the HTTPS form.");
            return;
        }
        String pending = conversations.takeReply(master.id(), actor, actor);
        switch (text) {
            case "/start", "/menu", "Main Menu", "/cancel", "Cancel" ->
                    home(master, actor, "Choose a management action.");
            case "Add New Bot", "/addbot" -> add(master, actor);
            case "My Bots", "/mybots" -> list(master, actor, "list", 0);
            case "Modify Bot" -> list(master, actor, "modify", 0);
            case "Manage Features" -> list(master, actor, "manage", 0);
            case "Settings" -> list(master, actor, "settings", 0);
            case "Bot Statistics" ->
                    home(
                            master,
                            actor,
                            "Message and usage statistics are unavailable. My Bots shows each bot’s status and enabled feature count.");
            case "/help", "Help" ->
                    home(
                            master,
                            actor,
                            "Use Add New Bot to connect a bot from @BotFather. Open My Bots to manage it. Use Cancel or Main Menu to exit a task.");
            case "Back", "/back" -> {
                if (pending != null && pending.startsWith("m:")) {
                    var parts = pending.split(":");
                    selected(master, actor, Long.parseLong(parts[2]), Integer.parseInt(parts[3]));
                } else home(master, actor, "Main Menu");
            }
            default -> {
                if (text.matches("/start result_[0-9]{1,19}")) {
                    selected(
                            master,
                            actor,
                            Long.parseLong(text.substring("/start result_".length())),
                            0);
                } else if (pending != null
                        && (pending.startsWith("m:rename:") || pending.startsWith("m:welcome:"))) {
                    var fields = pending.split(":");
                    long id = Long.parseLong(fields[2]);
                    boolean rename = fields[1].equals("rename");
                    int limit = rename ? 64 : 3000;
                    if (text.isBlank()
                            || text.length() > limit
                            || text.startsWith("/")
                            || (rename && text.lines().count() > 1)) {
                        conversations.awaitReply(master.id(), actor, actor, pending);
                        send(
                                master,
                                actor,
                                "Send plain text up to " + limit + " characters, or Cancel.",
                                null);
                        return;
                    }
                    edits.apply(
                            actor,
                            id,
                            new BotEditService.Edit(
                                    rename
                                            ? BotEditService.Field.NAME
                                            : BotEditService.Field.WELCOME,
                                    text));
                    selected(master, actor, id, Integer.parseInt(fields[3]));
                } else home(master, actor, "Choose an option below.");
            }
        }
    }

    private void route(BotContext master, long actor, String data, String pending) {
        var fields = data.split(":");
        String action = fields[1];
        long id = Long.parseLong(fields[2]);
        int page = Integer.parseInt(fields[3]);
        switch (action) {
            case "home", "cancel" -> home(master, actor, "Main Menu");
            case "add" -> add(master, actor);
            case "defaults" -> registration(master, actor, null);
            case "list", "manage", "modify", "settings", "sources" ->
                    list(master, actor, action, page);
            default -> {
                var bot = management.owned(actor, id);
                switch (action) {
                    case "view" -> selected(master, actor, id, page);
                    case "inherit" -> {
                        if (bot.getStatus() != Status.ACTIVE) throw new SecurityException();
                        registration(master, actor, id);
                    }
                    case "edit" -> {
                        var rows = new ArrayList<List<InlineButton>>();
                        String prompt =
                                "Modify @"
                                        + bot.getUsername()
                                        + " · "
                                        + bot.getDisplayName()
                                        + " · "
                                        + bot.getUpdateMode();
                        if (registrationUrl.startsWith("https://")) {
                            var url =
                                    URI.create(registrationUrl)
                                            .resolve("/api/bots/registrations/edit?id=" + id);
                            rows.add(
                                    List.of(
                                            new InlineButton(
                                                    "Edit all settings securely",
                                                    null,
                                                    url.toString())));
                            prompt +=
                                    "\nUse your owner key in the HTTPS editor for Telegram profile, commands, platform preferences, feature copying, update mode and token rotation. Never send credentials here.";
                        } else
                            prompt +=
                                    "\nConfigure the HTTPS registration URL to access the full editor.";
                        rows.add(
                                List.of(
                                        button("Display name", "rename", id, page),
                                        button("Welcome message", "welcome", id, page)));
                        rows.add(List.of(button("Manage Features", "features", id, page)));
                        rows.addAll(navigation(id, page).rows());
                        send(master, actor, prompt, new InlineKeyboard(rows));
                    }
                    case "rename", "welcome" -> {
                        conversations.awaitReply(master.id(), actor, actor, data);
                        String prompt =
                                action.equals("rename")
                                        ? "Send a new Telegram display name (up to 64 characters). Your Telegram username stays unchanged."
                                        : "Send a new welcome message for /start and /menu (up to 3000 characters).";
                        send(
                                master,
                                actor,
                                "@" + bot.getUsername() + "\n" + prompt,
                                navigation(id, page));
                    }
                    case "features", "enable", "disable" -> {
                        if (!action.equals("features")) {
                            if (fields.length != 5) throw new IllegalArgumentException();
                            String code =
                                    catalog.findById(Long.valueOf(fields[4]))
                                            .orElseThrow(SecurityException::new)
                                            .getFeatureCode();
                            edits.apply(
                                    actor,
                                    id,
                                    new BotEditService.Edit(
                                            action.equals("enable")
                                                    ? BotEditService.Field.ENABLE
                                                    : BotEditService.Field.DISABLE,
                                            code));
                        }
                        featureMenu(master, actor, bot, page);
                    }
                    case "activate", "deactivate", "start", "stop", "restart" -> {
                        if (bot.getStatus() == Status.DISABLED
                                && (action.equals("start") || action.equals("restart"))) {
                            send(master, actor, "Enable this bot first.", navigation(id, page));
                            return;
                        }
                        management.change(
                                actor,
                                id,
                                switch (action) {
                                    case "activate" -> BotManagementService.Operation.ENABLE;
                                    case "deactivate" -> BotManagementService.Operation.DISABLE;
                                    default ->
                                            BotManagementService.Operation.valueOf(
                                                    action.toUpperCase(Locale.ROOT));
                                });
                        selected(master, actor, id, page);
                    }
                    case "remove" -> {
                        if (bot.getStatus() != Status.DISABLED
                                && bot.getStatus() != Status.STOPPED
                                && bot.getStatus() != Status.FAILED) {
                            send(
                                    master,
                                    actor,
                                    "Stop the bot before removing it.",
                                    navigation(id, page));
                            return;
                        }
                        String confirm =
                                "m:yes:"
                                        + id
                                        + ":"
                                        + page
                                        + ":"
                                        + UUID.randomUUID()
                                                .toString()
                                                .replace("-", "")
                                                .substring(0, 16);
                        conversations.awaitReply(master.id(), actor, actor, confirm);
                        send(
                                master,
                                actor,
                                "Remove @"
                                        + bot.getUsername()
                                        + " and its saved settings and feature assignments? This cannot be undone. The bot will still exist in Telegram.",
                                new InlineKeyboard(
                                        List.of(
                                                List.of(
                                                        new InlineButton(
                                                                "Confirm removal", confirm, null)),
                                                List.of(button("Cancel", "view", id, page)))));
                    }
                    case "yes" -> {
                        if (!data.equals(pending)) throw new SecurityException();
                        try {
                            management.remove(actor, id, true);
                        } catch (IllegalStateException e) {
                            send(
                                    master,
                                    actor,
                                    "Removal requires a stopped bot without stored users.",
                                    navigation(id, page));
                            return;
                        }
                        home(master, actor, "Bot removed.");
                    }
                    default -> throw new IllegalArgumentException();
                }
            }
        }
    }

    private void add(BotContext master, long actor) {
        send(
                master,
                actor,
                "Open the official @BotFather and send /newbot. Choose a name and username, then keep the token private. Choose your feature setup below. Enter the token only in the HTTPS form.",
                new InlineKeyboard(
                        List.of(
                                List.of(
                                        new InlineButton(
                                                "Open BotFather", null, "https://t.me/BotFather")),
                                List.of(
                                        button("Default Features", "defaults", 0, 0),
                                        button("Copy from My Bots", "sources", 0, 0)),
                                exit())));
    }

    private void registration(BotContext master, long actor, Long source) {
        if (!registrationUrl.startsWith("https://")) {
            home(
                    master,
                    actor,
                    "The administrator must configure the HTTPS registration URL first.");
            return;
        }
        String url =
                registrationUrl
                        + "?master="
                        + master.username()
                        + (source == null ? "" : "&source=" + source);
        send(
                master,
                actor,
                "Open the secure form. Use your owner registration key and the BotFather token. Choose Webhook or Long Polling. Return here using the result link. Never paste credentials in chat.",
                new InlineKeyboard(
                        List.of(
                                List.of(new InlineButton("Register securely", null, url)),
                                List.of(button("Back", "add", 0, 0)),
                                exit())));
    }

    private void list(BotContext master, long actor, String purpose, int page) {
        var rows = new ArrayList<List<InlineButton>>();
        var slice = bots.managed(actor, purpose.equals("sources"), PageRequest.of(page, 5));
        String next =
                switch (purpose) {
                    case "manage" -> "features";
                    case "settings" -> "welcome";
                    case "modify" -> "edit";
                    case "sources" -> "inherit";
                    default -> "view";
                };
        StringBuilder text =
                new StringBuilder(
                        switch (purpose) {
                            case "sources" -> "Copy from an active bot";
                            case "modify" -> "Choose a bot to modify";
                            case "settings" -> "Choose a bot to edit its welcome message";
                            case "manage" -> "Choose a bot to manage features";
                            default -> "My Bots";
                        });
        text.append(" · Page ").append(page + 1);
        if (slice.isEmpty()) text.append("\nNo matching bots.");
        for (var bot : slice) {
            text.append("\n@")
                    .append(bot.getUsername())
                    .append(" · ")
                    .append(bot.getStatus())
                    .append(" · ")
                    .append(bot.getFeatureCount())
                    .append(" enabled");
            rows.add(List.of(button("@" + bot.getUsername(), next, bot.getId(), page)));
        }
        var pages = new ArrayList<InlineButton>();
        if (page > 0) pages.add(button("Previous", purpose, 0, page - 1));
        if (slice.hasNext()) pages.add(button("Next", purpose, 0, page + 1));
        if (!pages.isEmpty()) rows.add(pages);
        rows.add(
                List.of(
                        button("Back", purpose.equals("sources") ? "add" : "home", 0, 0),
                        button("Main Menu", "home", 0, 0)));
        send(master, actor, text.toString(), new InlineKeyboard(rows));
    }

    private void selected(BotContext master, long actor, long id, int page) {
        var bot = management.owned(actor, id);
        send(
                master,
                actor,
                bot.getDisplayName()
                        + " · @"
                        + bot.getUsername()
                        + "\n"
                        + bot.getStatus()
                        + " · "
                        + bot.getUpdateMode()
                        + "\nhttps://t.me/"
                        + bot.getUsername(),
                new InlineKeyboard(
                        List.of(
                                List.of(
                                        button("Modify Bot", "edit", id, page),
                                        button("Manage Features", "features", id, page)),
                                List.of(
                                        button("Bot Settings", "welcome", id, page),
                                        bot.getStatus() == Status.DISABLED
                                                ? button("Enable Bot", "activate", id, page)
                                                : button("Disable Bot", "deactivate", id, page)),
                                List.of(
                                        button("Start Bot", "start", id, page),
                                        button("Stop Bot", "stop", id, page)),
                                List.of(
                                        button("Restart Bot", "restart", id, page),
                                        button("Remove Bot", "remove", id, page)),
                                List.of(
                                        button("Back", "list", 0, page),
                                        button("Main Menu", "home", 0, 0)))));
    }

    private void featureMenu(BotContext master, long actor, Bot bot, int page) {
        if (bot.getStatus() != Status.ACTIVE) {
            send(
                    master,
                    actor,
                    "Start the bot before editing features.",
                    navigation(bot.getId(), page));
            return;
        }
        var enabled = features.enabled(actor, bot.getId());
        var rows = new ArrayList<List<InlineButton>>();
        for (var feature : features.available()) {
            String code = feature.getFeatureCode();
            boolean on = enabled.containsKey(code);

            rows.add(
                    List.of(
                            new InlineButton(
                                    (on ? "Disable " : "Enable ") + feature.getDisplayName(),
                                    "m:"
                                            + (on ? "disable" : "enable")
                                            + ":"
                                            + bot.getId()
                                            + ":"
                                            + page
                                            + ":"
                                            + feature.getId(),
                                    null)));
        }
        rows.addAll(navigation(bot.getId(), page).rows());
        send(master, actor, "Features for @" + bot.getUsername(), new InlineKeyboard(rows));
    }

    private InlineButton button(String text, String action, long id, int page) {
        return new InlineButton(text, "m:" + action + ":" + id + ":" + page, null);
    }

    private List<InlineButton> exit() {
        return List.of(button("Cancel", "cancel", 0, 0), button("Main Menu", "home", 0, 0));
    }

    private InlineKeyboard navigation(long id, int page) {
        return new InlineKeyboard(List.of(List.of(button("Back", "view", id, page)), exit()));
    }

    private void home(BotContext master, long actor, String text) {
        send(master, actor, text, keyboard.managementKeyboard());
    }

    private void send(BotContext master, long actor, String text, ReplyMarkup markup) {
        api.sendMessage(master, new SendMessageRequest(actor, text, markup));
    }
}
