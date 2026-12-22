package com.smartai.telegrambot.feature.groupsearch;

import com.smartai.telegrambot.dto.TelegramDtos.*;
import com.smartai.telegrambot.exception.TelegramApiException;
import com.smartai.telegrambot.feature.BotFeature;
import com.smartai.telegrambot.feature.FeatureConversations;
import com.smartai.telegrambot.feature.groupsearch.GroupSearchProvider.Scope;
import com.smartai.telegrambot.feature.groupsearch.SearchSessions.*;
import com.smartai.telegrambot.persistence.BotFeatureRepository;
import com.smartai.telegrambot.persistence.BotUserRepository;
import com.smartai.telegrambot.persistence.GroupSearchFavouriteRepository;
import com.smartai.telegrambot.persistence.TelegramPublicChat;
import com.smartai.telegrambot.service.TelegramApiService;
import com.smartai.telegrambot.service.TelegramKeyboardService;
import com.smartai.telegrambot.service.TypingIndicator;
import java.util.*;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

@Component
@Profile("database")
public class GroupSearchHandler implements BotFeature {
    private static final Logger log = LoggerFactory.getLogger(GroupSearchHandler.class);
    public static final String CODE = "group_search";
    private static final Metadata METADATA =
            new Metadata(
                    CODE,
                    "Group Search",
                    "Find public groups and channels and save favourites",
                    List.of(
                            new BotCommand("groupsearch", "Search public chats"),
                            new BotCommand("favourites", "View saved chats")),
                    Set.of("Find groups and channels"),
                    false,
                    Set.of("go"),
                    false,
                    Category.TELEGRAM,
                    List.of());
    private static final Pattern CALLBACK =
            Pattern.compile("group_search:go:([a-f0-9]{32}):([a-z]+[0-9]?)");
    private final TelegramApiService api;
    private final TelegramKeyboardService keyboard;
    private final FeatureConversations conversations;
    private final GroupSearchService search;
    private final SearchSessions sessions;
    private final GroupSearchFavouriteRepository favourites;
    private final BotUserRepository users;
    private final BotFeatureRepository settings;
    private final TypingIndicator typing;

    GroupSearchHandler(
            TelegramApiService api,
            TelegramKeyboardService keyboard,
            FeatureConversations conversations,
            GroupSearchService search,
            SearchSessions sessions,
            GroupSearchFavouriteRepository favourites,
            BotUserRepository users,
            BotFeatureRepository settings,
            TypingIndicator typing) {
        this.typing = typing;
        this.settings = settings;
        this.api = api;
        this.keyboard = keyboard;
        this.conversations = conversations;
        this.search = search;
        this.sessions = sessions;
        this.favourites = favourites;
        this.users = users;
    }

    @Override
    public GroupSearchSettings defaultConfiguration() {
        return GroupSearchSettings.DEFAULT;
    }

    private GroupSearchSettings defaults(long botId) {
        return settings.findByCode(botId, CODE)
                .map(row -> row.configuration(defaultConfiguration()))
                .orElse(defaultConfiguration());
    }

    public Metadata metadata() {
        return METADATA;
    }

    @Override
    public void onDisabled(long botId) {
        conversations.invalidateFeature(botId, CODE);
        sessions.clearBot(botId);
    }

    @Override
    public void cancel(Request request) {
        if (request.message().from() != null && request.message().from().id() != null)
            sessions.clear(
                    new Owner(
                            request.bot().id(),
                            request.message().chat().id(),
                            request.message().from().id()));
    }

    public void execute(Request request) {
        var callback = request.callback();
        var actor = callback == null ? request.message().from() : callback.from();
        if (actor == null || actor.id() == null) return;
        var owner = new Owner(request.bot().id(), request.message().chat().id(), actor.id());
        if (callback != null && !CODE.equals(callback.data())) {
            if (!navigate(request, owner, callback.data()))
                reply(
                        request,
                        "Invalid or expired action. Use the latest buttons, /groupsearch or /favourites.");
        } else if (request.continuation()) {
            start(request, owner);
        } else if (callback == null
                && "/favourites".equalsIgnoreCase(request.message().text().strip())) {
            saved(
                    request,
                    owner,
                    new View(
                            null,
                            SearchFilters.DEFAULT,
                            0,
                            defaults(owner.botId()).pageSize(),
                            null),
                    0);
        } else {
            prompt(request, owner);
        }
    }

    private void prompt(Request request, Owner owner) {
        sessions.clear(owner);
        conversations.awaitReply(owner.botId(), owner.chatId(), owner.userId(), CODE);
        reply(
                request,
                "Send 1–128 characters to search public groups and channels. Use /favourites for saved chats.");
    }

    private void reply(Request request, String text) {
        api.sendMessage(
                request.bot(),
                new SendMessageRequest(
                        request.message().chat().id(), text, keyboard.replyKeyboard(request)));
    }

    private void start(Request request, Owner owner) {
        // A new prompt, cancellation or favourites view supersedes an in-flight search.
        var defaults = defaults(owner.botId());
        var filters =
                new SearchFilters(
                        defaults.defaultScope(),
                        0,
                        SearchFilters.Order.RELEVANCE,
                        defaults.hideFlagged());
        String pending = sessions.put(owner, null);
        try {
            var result =
                    search.search(owner.botId(), request.message().text(), Scope.ALL)
                            .toCompletableFuture();
            typing.refreshWhile(
                    request.bot(),
                    owner.chatId(),
                    () -> !result.isDone() && sessions.current(owner, pending));
            result.handle(
                            (response, error) -> {
                                if (!sessions.current(owner, pending)) return null;
                                if (error != null) {
                                    var cause =
                                            error instanceof CompletionException
                                                    ? error.getCause()
                                                    : error;
                                    log.warn(
                                            "Public chat search failed ({})",
                                            cause.getClass().getSimpleName());
                                    reply(
                                            request,
                                            cause instanceof TelegramApiException apiError
                                                            && Objects.equals(
                                                                    apiError.getStatusCode(), 429)
                                                    ? "Search rate limit reached. Try /groupsearch later."
                                                    : "Search temporarily unavailable. Try /groupsearch later.");
                                } else {
                                    render(
                                            request,
                                            owner,
                                            new View(
                                                    response.results(),
                                                    filters,
                                                    0,
                                                    defaults.pageSize(),
                                                    null),
                                            "");
                                }
                                return null;
                            })
                    .exceptionally(
                            error -> {
                                log.warn(
                                        "Search completion failed ({})",
                                        error.getClass().getSimpleName());
                                return null;
                            });
        } catch (IllegalArgumentException invalid) {
            prompt(request, owner);
        } catch (RejectedExecutionException busy) {
            reply(request, "Search busy. Try /groupsearch later.");
        }
    }

    private boolean navigate(Request request, Owner owner, String data) {
        if (data == null) return false;
        var match = CALLBACK.matcher(data);
        if (!match.matches()) return false;
        var view = sessions.get(owner, match.group(1));
        if (view == null) return false;
        var action = match.group(2);
        boolean saved = view.favourites() != null;
        var page = view.visible();
        switch (action) {
            case "new" -> prompt(request, owner);
            case "back" -> {
                if (saved && view.results() != null)
                    render(
                            request,
                            owner,
                            new View(
                                    view.results(),
                                    view.filters(),
                                    view.page(),
                                    view.pageSize(),
                                    null),
                            "");
                else {
                    sessions.clear(owner);
                    reply(request, "Search closed. Use /groupsearch or /favourites to return.");
                }
            }
            case "prev", "next" -> {
                boolean next = action.equals("next");
                if (next ? !page.hasNext() : !page.hasPrevious()) return false;
                int index = page.getNumber() + (next ? 1 : -1);
                if (saved) saved(request, owner, view, index);
                else
                    render(
                            request,
                            owner,
                            new View(view.results(), view.filters(), index, view.pageSize(), null),
                            "");
            }
            case "scope", "min", "sort", "flags" -> {
                if (saved) return false;
                render(
                        request,
                        owner,
                        new View(
                                view.results(),
                                view.filters().change(action),
                                0,
                                view.pageSize(),
                                null),
                        "");
            }
            case "saved" -> {
                if (saved) return false;
                saved(request, owner, view, 0);
            }
            default -> {
                if (!action.matches(saved ? "remove[0-9]" : "save[0-9]")) return false;
                int index = action.charAt(action.length() - 1) - '0';
                if (index >= page.getNumberOfElements()) return false;
                long chatId = page.getContent().get(index).chatId();
                if (saved) {
                    favourites.removeChat(owner.botId(), owner.userId(), chatId);
                    saved(request, owner, view, page.getNumber());
                } else {
                    users.register(owner.botId(), owner.userId());
                    int added = favourites.saveChat(owner.botId(), owner.userId(), chatId);
                    render(
                            request,
                            owner,
                            view,
                            added == 1
                                    ? "Saved to favourites.\n"
                                    : "Already saved or no longer available.\n");
                }
            }
        }
        return true;
    }

    private void saved(Request request, Owner owner, View view, int index) {
        var page =
                favourites.saved(
                        owner.botId(), owner.userId(), PageRequest.of(index, view.pageSize()));
        if (index > 0 && page.isEmpty())
            page =
                    favourites.saved(
                            owner.botId(),
                            owner.userId(),
                            PageRequest.of(Math.max(0, page.getTotalPages() - 1), view.pageSize()));
        render(
                request,
                owner,
                new View(
                        view.results(),
                        view.filters(),
                        view.page(),
                        view.pageSize(),
                        page.map(TelegramPublicChat::toPublicChat)),
                "");
    }

    private void render(Request request, Owner owner, View view, String notice) {
        var page = view.visible();
        var token = sessions.put(owner, view);
        boolean saved = view.favourites() != null;
        var text =
                new StringBuilder(notice)
                        .append(saved ? "Favourites" : "Available results only")
                        .append(" · Page ")
                        .append(page.getNumber() + 1)
                        .append("/")
                        .append(Math.max(1, page.getTotalPages()));
        var rows = new ArrayList<List<InlineButton>>();
        if (!saved) {
            var filters = view.filters();
            text.append("\nTap a filter to cycle options.");
            if (filters.minimum() > 0) text.append("\nUnknown member counts excluded.");
            rows.add(
                    List.of(
                            button(token, "Type: " + filters.scope(), "scope"),
                            button(
                                    token,
                                    "Min: " + (filters.minimum() == 0 ? "Any" : filters.minimum()),
                                    "min")));
            rows.add(
                    List.of(
                            button(token, "Sort: " + filters.order(), "sort"),
                            button(
                                    token,
                                    filters.hideFlagged() ? "Scam/fake hidden" : "Scam/fake shown",
                                    "flags")));
        }
        if (page.isEmpty()) text.append(saved ? "\nNo saved chats." : "\nNo matching chats.");
        int i = 0;
        for (var chat : page) {
            String title =
                    Objects.requireNonNullElse(
                            chat.title(),
                            Objects.requireNonNullElse(chat.username(), "Title unavailable"));
            text.append("\n\n")
                    .append(i + 1)
                    .append(". ")
                    .append(
                            title.replaceAll("\\p{Cntrl}", " ")
                                    .substring(0, Math.min(200, title.length())))
                    .append(" · ")
                    .append(chat.type())
                    .append("\nMembers: ")
                    .append(chat.memberCount() == null ? "unknown" : chat.memberCount());
            if (chat.flagged()) text.append(" · Flagged scam/fake");
            var row = new ArrayList<InlineButton>();
            if (chat.publicLink() != null)
                row.add(new InlineButton("Open " + (i + 1), null, chat.publicLink()));
            else text.append(" · Link unavailable");
            row.add(
                    button(
                            token,
                            (saved ? "Remove " : "Save ") + (i + 1),
                            (saved ? "remove" : "save") + i));
            rows.add(row);
            i++;
        }
        var nav = new ArrayList<InlineButton>();
        if (page.hasPrevious()) nav.add(button(token, "Previous", "prev"));
        if (page.hasNext()) nav.add(button(token, "Next", "next"));
        if (!nav.isEmpty()) rows.add(nav);
        if (!saved) rows.add(List.of(button(token, "Favourites", "saved")));
        rows.add(List.of(button(token, "Back", "back"), button(token, "New search", "new")));
        api.sendMessage(
                request.bot(),
                new SendMessageRequest(owner.chatId(), text.toString(), new InlineKeyboard(rows)));
    }

    private InlineButton button(String token, String label, String action) {
        return new InlineButton(label, CODE + ":go:" + token + ":" + action, null);
    }
}
