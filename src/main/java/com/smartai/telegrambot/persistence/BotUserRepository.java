package com.smartai.telegrambot.persistence;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

public interface BotUserRepository extends Repository<BotUser, BotUserId> {
    BotUser save(BotUser entity);

    Optional<BotUser> findById(BotUserId id);

    @Transactional
    @Modifying
    @Query(
            value =
                    """
        insert into bot_users (bot_id,telegram_user_id)
        select b.id,:userId from bots b join bot_owners o on o.id=b.owner_id
        where b.id=:botId and b.status='ACTIVE' and b.bot_type='MANAGED' and o.status='ACTIVE'
        on conflict do nothing
        """,
            nativeQuery = true)
    void register(long botId, long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from BotUser u where u.id=:id")
    Optional<BotUser> lock(BotUserId id);

    boolean existsByIdBotId(long botId);
}
