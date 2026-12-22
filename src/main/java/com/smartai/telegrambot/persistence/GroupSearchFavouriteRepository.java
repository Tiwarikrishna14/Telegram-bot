package com.smartai.telegrambot.persistence;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

public interface GroupSearchFavouriteRepository extends Repository<TelegramPublicChat, Long> {
    @Transactional
    @Modifying
    @Query(
            value =
                    """
        insert into group_search_favourites (bot_id, bot_user_id, public_chat_id)
        select :botId, :userId, id from telegram_public_chats
        where telegram_chat_id=:chatId and availability_status='AVAILABLE'
        for key share
        on conflict do nothing
        """,
            nativeQuery = true)
    int saveChat(long botId, long userId, long chatId);

    @Transactional
    @Modifying
    @Query(
            value =
                    """
        delete from group_search_favourites f using telegram_public_chats c
        where f.bot_id=:botId and f.bot_user_id=:userId
          and f.public_chat_id=c.id and c.telegram_chat_id=:chatId
        """,
            nativeQuery = true)
    int removeChat(long botId, long userId, long chatId);

    @Query(
            value =
                    """
        select c.* from group_search_favourites f join telegram_public_chats c on c.id=f.public_chat_id
        where f.bot_id=:botId and f.bot_user_id=:userId order by f.id desc
        """,
            countQuery =
                    """
        select count(*) from group_search_favourites where bot_id=:botId and bot_user_id=:userId
        """,
            nativeQuery = true)
    Page<TelegramPublicChat> saved(long botId, long userId, Pageable page);
}
