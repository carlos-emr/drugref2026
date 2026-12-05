/*
 * Copyright (c) 2026 CARLOS EMR Project Contributors. All Rights Reserved.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package io.github.carlos_emr.drugref2026.util;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;

/**
 * Captures the formatted messages one class's Log4j2 logger emits, for as long as it is open.
 *
 * <p>It adds a logger configuration for exactly that class (inheriting the level and, being
 * additive, the appenders of its parent), so the logger keeps behaving as configured; closing it
 * removes that configuration again. Use it in try-with-resources.</p>
 *
 * @since 2026-12-04
 */
public final class LogCapture implements AutoCloseable {

    private final LoggerContext context = (LoggerContext) LogManager.getContext(false);
    private final String loggerName;
    private final List<String> messages = new CopyOnWriteArrayList<>();
    private final AbstractAppender appender;

    private LogCapture(Class<?> type) {
        this.loggerName = type.getName();
        appender = new AbstractAppender("capture-" + UUID.randomUUID(), null, null, true, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent event) {
                messages.add(event.getLevel() + " " + event.getMessage().getFormattedMessage());
            }
        };
        appender.start();
        Configuration configuration = context.getConfiguration();
        if (configuration.getLoggers().containsKey(loggerName)) {
            throw new IllegalStateException("a logger configuration for " + loggerName + " already exists");
        }
        LoggerConfig capture = new LoggerConfig(loggerName, null, true);
        capture.addAppender(appender, null, null);
        configuration.addLogger(loggerName, capture);
        context.updateLoggers();
    }

    /** Starts capturing what the logger of {@code type} (as {@code MiscUtils.getLogger()} names it) emits. */
    public static LogCapture of(Class<?> type) {
        return new LogCapture(type);
    }

    /** Each captured event as {@code "<LEVEL> <message>"}, in order. */
    public List<String> messages() {
        return List.copyOf(messages);
    }

    @Override
    public void close() {
        context.getConfiguration().removeLogger(loggerName);
        context.updateLoggers();
        appender.stop();
    }
}
