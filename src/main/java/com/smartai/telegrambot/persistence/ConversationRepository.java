package com.smartai.telegrambot.persistence;

import java.util.*;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.Repository;

public interface ConversationRepository extends Repository<Conversation, Long> {
    Conversation save(Conversation conversation);

    Optional<Conversation> findByOwnerAndId(BotUserId owner, long id);

    Slice<Conversation> findByOwnerOrderByIdDesc(BotUserId owner, Pageable page);

    void deleteByOwnerAndId(BotUserId owner, long id);

    @Modifying
    @Query(
            value =
                    """
        insert into conversation_messages (bot_id,telegram_user_id,conversation_id,telegram_message_id,body,media)
        values (:botId,:userId,:id,:messageId,:body,cast(:media as jsonb))
        """,
            nativeQuery = true)
    void append(long botId, long userId, long id, Long messageId, String body, String media);

    interface Entry {
        String getBody();

        String getMedia();

        boolean isPhoto();

        Long getMessageId();
    }

    @Query(
            value =
                    """
        select body,cast(media as text) as media, jsonb_exists(media,'photo') as photo, telegram_message_id as "messageId"
        from conversation_messages where bot_id=:botId and telegram_user_id=:userId and conversation_id=:id
        order by id desc
        """,
            nativeQuery = true)
    Slice<Entry> history(long botId, long userId, long id, Pageable page);

    @Modifying
    @Query(
            value =
                    """
        delete from conversation_messages where bot_id=:botId and telegram_user_id=:userId and conversation_id=:id
        """,
            nativeQuery = true)
    void clear(long botId, long userId, long id);
}
