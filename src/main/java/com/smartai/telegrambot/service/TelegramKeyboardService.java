package com.smartai.telegrambot.service;

import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.feature.BotFeature;
import com.smartai.telegrambot.feature.FeatureConversations;
import com.smartai.telegrambot.persistence.BotSettingsRepository;
import com.smartai.telegrambot.persistence.BotUserId;
import com.smartai.telegrambot.persistence.BotUserRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class TelegramKeyboardService {
    private final Optional<BotSettingsRepository> settings;

    private final FeatureConversations conversations;

    private final Optional<BotUserRepository> users;

    public TelegramKeyboardService(
            Optional<BotSettingsRepository> settings, FeatureConversations conversations) {
        this(settings, conversations, Optional.empty());
    }

    @Autowired
    public TelegramKeyboardService(
            Optional<BotSettingsRepository> settings,
            FeatureConversations conversations,
            Optional<BotUserRepository> users) {
        this.users = users;
        this.settings = settings;
        this.conversations = conversations;
    }

    public ReplyKeyboard managementKeyboard() {
        return new ReplyKeyboard(
                List.of(
                        List.of("Add New Bot", "My Bots"),
                        List.of("Modify Bot", "Manage Features"),
                        List.of("Bot Statistics", "Settings"),
                        List.of("Help", "Main Menu")),
                true,
                false,
                true,
                "Choose a management action");
    }

    public ReplyMarkup replyKeyboard(BotFeature.Request request) {
        if (!request.showKeyboard()) return new RemoveKeyboard(true);
        var message = request.message();
        var actor = request.callback() == null ? message.from() : request.callback().from();
        boolean pending =
                actor != null
                        && actor.id() != null
                        && conversations.awaitingReply(
                                request.bot().id(), message.chat().id(), actor.id());
        return mainKeyboard(
                request.bot(),
                pending ? List.of("Back", "Cancel") : request.menuActions(),
                message.chat().id());
    }

    public ReplyMarkup mainKeyboard(BotContext bot, List<String> actions) {
        return mainKeyboard(bot, actions, null);
    }

    public ReplyMarkup mainKeyboard(BotContext bot, List<String> actions, Long userId) {
        if (actions.isEmpty()) return new RemoveKeyboard(true);
        var rows = new ArrayList<List<String>>();
        for (int i = 0; i < actions.size(); i += 2)
            rows.add(actions.subList(i, Math.min(i + 2, actions.size())));
        var prefs = settings.flatMap(repo -> repo.findById(bot.id())).orElse(null);
        boolean once = prefs != null && prefs.oneTimeKeyboard();
        String language = prefs == null ? null : prefs.getLanguage();
        if (userId != null)
            language =
                    users.flatMap(repo -> repo.findById(new BotUserId(bot.id(), userId)))
                            .map(u -> u.getLanguage())
                            .orElse(language);
        String prompt =
                switch (language == null ? "en" : language) {
                    case "es" -> "Elige una opción o pregunta algo";
                    case "fr" -> "Choisissez une option ou posez une question";
                    case "de" -> "Option wählen oder eine Frage stellen";
                    case "hi" -> "विकल्प चुनें या सवाल पूछें";
                    default -> "Select an option or ask anything";
                };
        return new ReplyKeyboard(rows, true, once, !once, prompt);
    }
}
