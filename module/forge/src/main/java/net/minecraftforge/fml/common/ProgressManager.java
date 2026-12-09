/*
 * Minecraft Forge
 * Copyright (c) 2016-2020.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation version 2.1
 * of the License.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301  USA
 */

package net.minecraftforge.fml.common;

import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

import com.google.common.base.Joiner;

/**
 * ProgressManager allows you to create loading bars
 * that appear durning Mod Loading
 */
public class ProgressManager
{
    private static final List<ProgressBar> bars = new CopyOnWriteArrayList<ProgressBar>();

    public interface Listener
    {
        void onPush(ProgressBar bar);
        void onStep(ProgressBar bar);
        void onPop(ProgressBar bar);
    }

    private static volatile Listener listener;

    // Bars step tens of thousands of times in large packs, so the message, listener and window pump only refresh this often
    private static final long REFRESH_NANOS = 100_000_000L;

    private static volatile long lastRefresh = System.nanoTime() - REFRESH_NANOS;

    private static void processWindowMessages()
    {
        long now = System.nanoTime();
        if (now - lastRefresh >= REFRESH_NANOS)
        {
            lastRefresh = now;
            FMLCommonHandler.instance().processWindowMessages();
        }
    }

    public static void setListener(Listener l)
    {
        listener = l;
    }

    /**
     * Create a progress bar with a title and number of steps
     *
     * @param title The title of the bar
     * @param steps The ammout of steps
     */
    public static ProgressBar push(String title, int steps)
    {
        return push(title, steps, false);
    }

    /**
     * Not a fully fleshed out API, may change in future MC versions.
     * However feel free to use and suggest additions.
     */
    public static ProgressBar push(String title, int steps, boolean timeEachStep)
    {
        return push(title, steps, timeEachStep, null);
    }

    /**
     * Not a fully fleshed out API, may change in future MC versions.
     * However feel free to use and suggest additions.
     */
    public static ProgressBar push(String title, int steps, boolean timeEachStep, Object phaseTag)
    {
        ProgressBar bar = new ProgressBar(title, steps, phaseTag);
        bars.add(bar);
        if (timeEachStep)
        {
            bar.timeEachStep();
        }
        Listener l = listener;
        if (l != null) l.onPush(bar);
        processWindowMessages();
        return bar;
    }

    public static boolean isDisplayVSyncForced() {
        return FMLCommonHandler.instance().isDisplayVSyncForced();
    }
    /**
     * Not a fully fleshed out API, may change in future MC versions.
     * However feel free to use and suggest additions.
     */
    public static void pop(ProgressBar bar)
    {
        if(bar.getSteps() != bar.getStep()) throw new IllegalStateException("can't pop unfinished ProgressBar " + bar.getTitle());
        bars.remove(bar);
        Listener l = listener;
        if (l != null) l.onPop(bar);
        if (bar.getSteps() != 0)
        {
            long newTime = System.nanoTime();
            if (bar.timeEachStep)
            {
                String timeString = String.format("%.3f", ((float) (newTime - bar.lastTime) / 1000000 / 1000));
                FMLLog.log.debug("Bar Step: {} - {} took {}s", bar.getTitle(), bar.getMessage(), timeString);
            }
            String timeString = String.format("%.3f", ((float) (newTime - bar.startTime) / 1000000 / 1000));
            if (bar.getSteps() == 1)
                FMLLog.log.debug("Bar Finished: {} - {} took {}s", bar.getTitle(), bar.getMessage(), timeString);
            else
                FMLLog.log.debug("Bar Finished: {} took {}s", bar.getTitle(), timeString);
        }
        processWindowMessages();
    }

    /*
     * Internal use only.
     */
    public static Iterator<ProgressBar> barIterator()
    {
        return bars.iterator();
    }


    /**
     * Not a fully fleshed out API, may change in future MC versions.
     * However feel free to use and suggest additions.
     */
    public static class ProgressBar
    {
        private final String title;
        private final int steps;
        private volatile int step = 0;
        private volatile String message = "";
        private boolean timeEachStep = false;
        private long startTime = System.nanoTime();
        private long lastTime = startTime;
        private final Object phaseTag;

        private ProgressBar(String title, int steps)
        {
            this(title, steps, null);
        }

        private ProgressBar(String title, int steps, Object phaseTag)
        {
            this.title = title;
            this.steps = steps;
            this.phaseTag = phaseTag;
        }

        public void step(Class<?> classToName, String... extra)
        {
            step(ClassNameUtils.shortName(classToName)+Joiner.on(' ').join(extra));
        }

        /**
         * Move to the next step in a bar.
         *
         * @param message The message to display inside a the bar
         */
        public void step(String message)
        {
            step(() -> message);
        }

        /**
         * Move to the next step in a bar, building the message only when the bar shows it.
         */
        public void step(Supplier<String> message)
        {
            if(step >= steps) throw new IllegalStateException("too much steps for ProgressBar " + title);
            if (timeEachStep && step != 0)
            {
                long newTime = System.nanoTime();
                FMLLog.log.debug(String.format("Bar Step: %s - %s took %.3fs", getTitle(), getMessage(), ((float)(newTime - lastTime) / 1000000 / 1000)));
                lastTime = newTime;
            }
            step++;
            long now = System.nanoTime();
            if (step != 1 && step != steps && !timeEachStep && now - lastRefresh < REFRESH_NANOS) return;
            lastRefresh = now;
            this.message = FMLCommonHandler.instance().stripSpecialChars(message.get());
            Listener l = listener;
            if (l != null) l.onStep(this);
            FMLCommonHandler.instance().processWindowMessages();
        }

        public String getTitle()
        {
            return title;
        }

        public int getSteps()
        {
            return steps;
        }

        public int getStep()
        {
            return step;
        }

        public String getMessage()
        {
            return message;
        }

        public Object getPhaseTag()
        {
            return phaseTag;
        }

        public void timeEachStep()
        {
            this.timeEachStep = true;
        }
    }
}
