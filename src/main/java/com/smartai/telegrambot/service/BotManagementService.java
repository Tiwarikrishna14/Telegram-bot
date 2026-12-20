package com.smartai.telegrambot.service;

import com.smartai.telegrambot.persistence.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@Profile("database")
public class BotManagementService {
    private final TransactionTemplate transactions;
    private final BotRepository bots;
    private final BotSettingsRepository settings;
    private final BotUserRepository users;
    private final BotFeatureRepository assignments;
    private final ObjectProvider<BotRegistry> runtime;

    public BotManagementService(
            BotRepository bots,
            BotSettingsRepository settings,
            BotUserRepository users,
            BotFeatureRepository assignments,
            ObjectProvider<BotRegistry> runtime,
            TransactionTemplate transactions) {
        this.transactions = transactions;

        this.bots = bots;
        this.settings = settings;
        this.users = users;
        this.assignments = assignments;
        this.runtime = runtime;
    }

    public Bot owned(long actor, long id) {
        return bots.managedById(actor, id).orElseThrow(SecurityException::new);
    }

    public enum Operation {
        START,
        STOP,
        ENABLE,
        DISABLE,
        RESTART
    }

    public void change(long actor, long id, Operation action) {
        var registry = runtime.getObject();
        synchronized (registry) {
            var bot = owned(actor, id);
            var previous = bot.getStatus();
            if (previous == Status.FAILED || previous == Status.PENDING)
                throw new IllegalStateException("Complete registration first");
            if (action == Operation.STOP || action == Operation.DISABLE) {
                var target =
                        action == Operation.DISABLE || previous == Status.DISABLED
                                ? Status.DISABLED
                                : Status.STOPPED;
                if (previous != target) {
                    bot.setStatus(target);
                    bots.save(bot);
                }
                registry.unregister(id);
                return;
            }
            if (previous == Status.DISABLED && action != Operation.ENABLE)
                throw new IllegalStateException("Enable the bot first");
            if (previous != Status.ACTIVE) {
                bot.setStatus(Status.ACTIVE);
                bot = bots.save(bot);
            }
            try {
                var context = BotContext.from(bot, true, false);
                if (action == Operation.RESTART) registry.restart(context);
                else registry.register(context);
            } catch (RuntimeException failure) {
                bot.setStatus(previous == Status.DISABLED ? Status.DISABLED : Status.STOPPED);
                bots.save(bot);
                throw failure;
            }
        }
    }

    public void remove(long actor, long id, boolean confirmed) {
        var registry = runtime.getObject();
        synchronized (registry) {
            var bot = owned(actor, id);
            if (!confirmed) throw new IllegalArgumentException("Removal requires confirmation");
            if ((bot.getStatus() != Status.STOPPED
                            && bot.getStatus() != Status.DISABLED
                            && bot.getStatus() != Status.FAILED)
                    || users.existsByIdBotId(id))
                throw new IllegalStateException(
                        "Only stopped bots without user records can be removed");
            registry.unregister(id);
            transactions.executeWithoutResult(
                    tx -> {
                        assignments.deleteByIdBotId(id);
                        settings.deleteById(id);
                        bots.delete(bot);
                    });
        }
    }
}
