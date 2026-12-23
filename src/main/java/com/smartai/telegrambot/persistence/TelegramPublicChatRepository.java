package com.smartai.telegrambot.persistence;

import com.smartai.telegrambot.feature.groupsearch.PublicChat;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface TelegramPublicChatRepository extends Repository<TelegramPublicChat, Long> {
    @Modifying
    @Query(
            value =
                    """
        insert into telegram_public_chats as c
            (telegram_chat_id, telegram_supergroup_id, title, username, description, chat_type,
             member_count, verified, scam, fake, availability_status, last_synced_at)
        values (:#{#chat.chatId()}, :#{#chat.supergroupId()}, :#{#chat.title()}, :#{#chat.username()},
                :#{#chat.description()}, :#{#chat.type().name()}, :#{#chat.memberCount()},
                :#{#chat.verified()}, :#{#chat.scam()}, :#{#chat.fake()}, 'AVAILABLE', :#{#chat.retrievedAt()})
        on conflict (telegram_chat_id) do update set
            telegram_supergroup_id=excluded.telegram_supergroup_id, title=excluded.title,
            username=excluded.username, description=excluded.description, chat_type=excluded.chat_type,
            member_count=excluded.member_count, verified=excluded.verified, scam=excluded.scam,
            fake=excluded.fake, availability_status=excluded.availability_status,
            last_synced_at=excluded.last_synced_at
        where c.last_synced_at <= excluded.last_synced_at
        """,
            nativeQuery = true)
    void upsert(@Param("chat") PublicChat chat);

    @Modifying
    @Query(
            value =
                    """
        delete from telegram_public_chats where id in (
            select c.id from telegram_public_chats c
            where not exists (select 1 from group_search_results r where r.public_chat_id=c.id)
              and not exists (select 1 from group_search_favourites f where f.public_chat_id=c.id)
            order by c.id limit 1000 for update skip locked)
        """,
            nativeQuery = true)
    int deleteUnreferenced();
}
