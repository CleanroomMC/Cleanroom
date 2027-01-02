/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.entity;

import com.cleanroommc.cleanroom.common.registry.EntitySpawn;
import zone.rong.imaginebreaker.Index;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.entity.Entity;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.network.internal.EntitySpawnHandler;
import net.minecraftforge.fml.common.network.internal.FMLMessage.EntitySpawnMessage;
import net.minecraftforge.fml.common.network.internal.FMLNetworkHandler;
import net.minecraftforge.fml.common.network.internal.FMLRuntimeCodec;
import net.minecraftforge.fml.common.registry.EntityEntryBuilder;
import net.minecraftforge.fml.common.registry.EntityRegistry;
import net.minecraftforge.fml.common.registry.EntityRegistry.EntityRegistration;
import net.minecraftforge.fml.common.registry.IThrowableEntity;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * An entity's builder decides how the client creates it.
 */
public class EntitySpawnFactoryTest {

    private final World world = mock(World.class);

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    private static <E extends Entity> EntityRegistration register(Class<? extends E> type,
            EntityEntryBuilder<E> builder) {
        String name = type.getSimpleName().toLowerCase();
        ((EntityEntryBuilder<?>.BuiltEntityEntry) builder.entity(type)
                .id("test:" + name, 1)
                .name(name)
                .build()).addedToRegistry();
        return EntityRegistry.instance().lookupModSpawn(type, false);
    }

    private static EntitySpawnMessage sent(EntityRegistration registration, Entity entity) throws Exception {
        ModContainer mod = mock(ModContainer.class);
        when(mod.getModId()).thenReturn("test");
        FMLRuntimeCodec codec = new FMLRuntimeCodec();
        ByteBuf buffer = Unpooled.buffer();
        codec.encodeInto(null, new EntitySpawnMessage(registration, entity, mod), buffer);
        EntitySpawnMessage received = new EntitySpawnMessage();
        codec.decodeInto(null, buffer, received);
        return received;
    }

    @Test
    void theSpawnFactoryGetsWhatTheServerSent() throws Exception {
        List<EntitySpawn> spawns = new ArrayList<>();
        EntityRegistration registration = register(Thrown.class,
                EntityEntryBuilder.<Thrown>create().spawnFactory(spawn -> {
                    spawns.add(spawn);
                    return new Thrown(null);
                }));
        Thrown thrower = new Thrown(null);
        Thrown entity = new Thrown(null);
        entity.setLocationAndAngles(1.5, 64, -3.25, 90, 45);
        entity.motionX = 0.5;
        entity.motionZ = -1;
        entity.setThrower(thrower);
        when(world.getEntityByID(thrower.getEntityId())).thenReturn(thrower);

        assertThat(registration.newInstance(spawn(sent(registration, entity)))).isInstanceOf(Thrown.class);

        assertThat(spawns).containsExactly(new EntitySpawn(world, entity.getEntityId(), entity.getUniqueID(), 1.5, 64,
                -3.25, 90, 45, 0, thrower, 0.5, 0, -1));
    }

    @Test
    void theUsualFactoryStaysTheDefault() throws Exception {
        Plain created = new Plain(null);
        EntityRegistration registration = register(Plain.class,
                EntityEntryBuilder.<Plain>create().factory(world -> created));

        assertThat(registration.newInstance(spawn(sent(registration, new Plain(null))))).isSameAs(created);
        assertThat(registration.usesVanillaSpawning()).isFalse();
    }

    @Test
    void vanillaSpawningSendsNoForgePacket() {
        assertThat(register(Vanilla.class,
                        EntityEntryBuilder.<Vanilla>create().vanillaSpawning()).usesVanillaSpawning()).isTrue();
        assertThat(FMLNetworkHandler.getEntitySpawningPacket(new Vanilla(null))).isNull();
    }

    private EntitySpawn spawn(EntitySpawnMessage message) {
        var breaker = Index.get();
        return (EntitySpawn) breaker.invoke(null, breaker.declaredMethod(EntitySpawnHandler.class, "spawn",
                        EntitySpawnMessage.class, World.class),
                message, world);
    }

    public static class Plain extends Entity {

        public Plain(World world) {
            super(world);
        }

        @Override
        protected void entityInit() { }

        @Override
        protected void readEntityFromNBT(NBTTagCompound compound) { }

        @Override
        protected void writeEntityToNBT(NBTTagCompound compound) { }

    }

    public static class Vanilla extends Plain {

        public Vanilla(World world) {
            super(world);
        }

    }

    public static class Thrown extends Plain implements IThrowableEntity {

        private Entity thrower;

        public Thrown(World world) {
            super(world);
        }

        @Override
        public Entity getThrower() {
            return thrower;
        }

        @Override
        public void setThrower(Entity entity) {
            this.thrower = entity;
        }

    }

}
