package com.smartai.telegrambot.persistence;

import java.util.Optional;
import org.springframework.data.repository.Repository;

public interface BotOwnerRepository extends Repository<BotOwner, Long> {
    BotOwner save(BotOwner entity);

    Optional<BotOwner> findById(Long id);

    Optional<BotOwner> findByTelegramUserId(long telegramUserId);

    boolean existsByTelegramUserIdAndStatus(long telegramUserId, Status status);
}
