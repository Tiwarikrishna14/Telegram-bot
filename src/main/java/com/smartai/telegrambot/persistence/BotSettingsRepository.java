package com.smartai.telegrambot.persistence;

import java.util.Optional;
import org.springframework.data.repository.Repository;

public interface BotSettingsRepository extends Repository<BotSettings, Long> {
    BotSettings save(BotSettings entity);

    Optional<BotSettings> findById(Long id);

    boolean existsByBotIdAndShowTypingTrue(long botId);

    void deleteById(Long botId);
}
