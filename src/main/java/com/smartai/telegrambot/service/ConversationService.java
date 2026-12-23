package com.smartai.telegrambot.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartai.telegrambot.dto.TelegramDtos.Message;
import com.smartai.telegrambot.persistence.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("database")
@Transactional
public class ConversationService {
    private final BotUserRepository users;
    private final ConversationRepository chats;
    private final ObjectMapper mapper;

    public ConversationService(
            BotUserRepository users, ConversationRepository chats, ObjectMapper mapper) {
        this.users = users;
        this.chats = chats;
        this.mapper = mapper;
    }

    public void register(BotUserId owner) {
        users.register(owner.botId(), owner.telegramUserId());
    }

    public void cancelPendingActionIfPresent(BotUserId owner) {
        users.lock(owner)
                .ifPresent(
                        user -> {
                            if (user.getActiveConversationId() != null)
                                owned(owner, user.getActiveConversationId()).setPendingAction(null);
                        });
    }

    private BotUser lock(BotUserId owner) {
        return users.lock(owner).orElseThrow(SecurityException::new);
    }

    private Conversation owned(BotUserId owner, long id) {
        return chats.findByOwnerAndId(owner, id).orElseThrow(SecurityException::new);
    }

    private void leave(BotUser user) {
        if (user.getActiveConversationId() != null)
            owned(user.getId(), user.getActiveConversationId()).setPendingAction(null);
    }

    private Conversation create(BotUser user) {
        var chat = chats.save(new Conversation(user.getId()));
        user.setActiveConversationId(chat.getId());
        chat.setSelectedFeature("chats");
        return chat;
    }

    public long newChat(BotUserId owner) {
        var user = lock(owner);
        leave(user);
        return create(user).getId();
    }

    public void select(BotUserId owner, long id) {
        var user = lock(owner);
        var chat = owned(owner, id);
        leave(user);
        user.setActiveConversationId(id);
        chat.setPendingAction(null);
    }

    public boolean language(BotUserId owner, String language) {
        if (!Arrays.asList(Locale.getISOLanguages()).contains(language)) return false;
        lock(owner).setLanguage(language);
        return true;
    }

    public Slice<Conversation> list(BotUserId owner, int page) {
        return chats.findByOwnerOrderByIdDesc(owner, PageRequest.of(page, 8));
    }

    public Slice<ConversationRepository.Entry> history(BotUserId owner, long id, int page) {
        lock(owner);
        owned(owner, id);
        return chats.history(owner.botId(), owner.telegramUserId(), id, PageRequest.of(page, 5));
    }

    public long append(BotUserId owner, Message message) {
        if (message.chat() == null
                || !"private".equals(message.chat().type())
                || !Objects.equals(message.chat().id(), owner.telegramUserId())
                || message.from() == null
                || !Objects.equals(message.from().id(), owner.telegramUserId()))
            throw new SecurityException();
        var user = lock(owner);
        var chat =
                user.getActiveConversationId() == null
                        ? create(user)
                        : owned(owner, user.getActiveConversationId());
        chat.setSelectedFeature("chats");
        chat.setPendingAction(null);
        var media = mapper.createObjectNode();
        if (message.photo() != null && !message.photo().isEmpty())
            media.set("photo", mapper.valueToTree(message.photo()));
        if (message.document() != null)
            media.set("document", mapper.valueToTree(message.document()));
        String body = message.text() != null ? message.text() : message.caption();
        if (media.isEmpty() && (body == null || body.isBlank()))
            throw new IllegalArgumentException();
        chats.append(
                owner.botId(),
                owner.telegramUserId(),
                chat.getId(),
                message.messageId(),
                body,
                media.isEmpty() ? null : media.toString());
        return chat.getId();
    }

    public long requestRemoval(BotUserId owner, String action) {
        if (!Set.of("clear", "delete").contains(action)) throw new IllegalArgumentException();
        var user = lock(owner);
        if (user.getActiveConversationId() == null) throw new IllegalArgumentException();
        var chat = owned(owner, user.getActiveConversationId());
        chat.setPendingAction(action);
        return chat.getId();
    }

    public void cancelRemoval(BotUserId owner, long id) {
        var user = lock(owner);
        if (!Objects.equals(user.getActiveConversationId(), id)) throw new SecurityException();
        owned(owner, id).setPendingAction(null);
    }

    public void confirmRemoval(BotUserId owner, long id, String action) {
        var user = lock(owner);
        if (!Objects.equals(user.getActiveConversationId(), id)) throw new SecurityException();
        var chat = owned(owner, id);
        if (!Objects.equals(chat.getPendingAction(), action)) throw new SecurityException();
        switch (action) {
            case "clear" -> {
                chats.clear(owner.botId(), owner.telegramUserId(), id);
                chat.setPendingAction(null);
                chat.setSelectedFeature(null);
            }
            case "delete" -> {
                user.setActiveConversationId(null);
                chats.deleteByOwnerAndId(owner, id);
            }
            default -> throw new IllegalArgumentException();
        }
    }
}
