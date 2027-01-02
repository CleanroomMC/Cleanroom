/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.console;

import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.Core;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.Layout;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.config.plugins.Plugin;
import org.apache.logging.log4j.core.config.plugins.PluginAttribute;
import org.apache.logging.log4j.core.config.plugins.PluginElement;
import org.apache.logging.log4j.core.config.plugins.PluginFactory;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.jspecify.annotations.Nullable;

import java.io.Serializable;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

/**
 * Holds the latest lines for the dedicated server's GUI, in place of Mojang's {@code QueueLogAppender}.
 */
@Plugin(name = "ServerGui", category = Core.CATEGORY_NAME, elementType = Appender.ELEMENT_TYPE)
public final class ServerGuiAppender extends AbstractAppender {

    private static final BlockingQueue<String> LINES = new ArrayBlockingQueue<>(250);

    private ServerGuiAppender(String name, @Nullable Filter filter, Layout<? extends Serializable> layout) {
        super(name, filter, layout, true, Property.EMPTY_ARRAY);
    }

    @PluginFactory
    public static ServerGuiAppender createAppender(@PluginAttribute("name") String name,
            @PluginElement("Filter") @Nullable Filter filter,
            @PluginElement("Layout") @Nullable Layout<? extends Serializable> layout) {
        return new ServerGuiAppender(name, filter, layout == null ? PatternLayout.createDefaultLayout() : layout);
    }

    /**
     * Blocks until a line is logged.
     *
     * @return the next line, or null once the waiting thread is interrupted
     */
    @Nullable
    public static String next() {
        try {
            return LINES.take();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    @Override
    public void append(LogEvent event) {
        String line = getLayout().toSerializable(event).toString();
        while (!LINES.offer(line)) {
            LINES.poll();
        }
    }

}
