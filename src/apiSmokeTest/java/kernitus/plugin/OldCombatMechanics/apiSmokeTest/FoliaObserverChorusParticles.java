/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 */
package kernitus.plugin.OldCombatMechanics.apiSmokeTest;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import java.lang.reflect.Field;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.entity.Player;

/** Watches the native particle packets written to one test client's connection. */
final class FoliaObserverChorusParticles extends ChannelOutboundHandlerAdapter {
  private static final String HANDLER = "ocm_test_chorus_particles";
  private final int actorId;
  final AtomicInteger entityEffects = new AtomicInteger();
  final AtomicInteger directionalEffects = new AtomicInteger();
  volatile Directional lastDirectional;
  private final Channel channel;
  volatile ReflectiveOperationException decodeFailure;

  private FoliaObserverChorusParticles(Channel channel, int actorId) {
    this.channel = channel;
    this.actorId = actorId;
  }

  static CompletableFuture<FoliaObserverChorusParticles> observe(Player recipient, int actorId) {
    final CompletableFuture<FoliaObserverChorusParticles> attached = new CompletableFuture<>();
    try {
      final Object handle = recipient.getClass().getMethod("getHandle").invoke(recipient);
      final Object listener = handle.getClass().getField("connection").get(handle);
      final Object connection = listener.getClass().getField("connection").get(listener);
      final Channel channel = (Channel) connection.getClass().getField("channel").get(connection);
      final FoliaObserverChorusParticles observer =
          new FoliaObserverChorusParticles(channel, actorId);
      channel
          .eventLoop()
          .execute(
              () -> {
                try {
                  channel.pipeline().addAfter("encoder", HANDLER, observer);
                  attached.complete(observer);
                } catch (RuntimeException failure) {
                  attached.completeExceptionally(failure);
                }
              });
    } catch (ReflectiveOperationException failure) {
      attached.completeExceptionally(failure);
    }
    return attached;
  }

  @Override
  public void write(ChannelHandlerContext context, Object packet, ChannelPromise promise)
      throws Exception {
    final Class<?> type = packet.getClass();
    try {
      if (type.getSimpleName().equals("ClientboundEntityEventPacket")
          && ((Number) type.getMethod("getEventId").invoke(packet)).intValue() == 46) {
        final Field id = type.getDeclaredField("entityId");
        id.setAccessible(true);
        if (id.getInt(packet) == actorId) entityEffects.incrementAndGet();
      } else if (type.getSimpleName().equals("ClientboundLevelEventPacket")
          && ((Number) type.getMethod("getType").invoke(packet)).intValue() == 2017) {
        final int data = (int) type.getMethod("getData").invoke(packet);
        final Object origin = type.getMethod("getPos").invoke(packet);
        final Class<?> pos = origin.getClass();
        lastDirectional =
            new Directional(
                (int) pos.getMethod("getX").invoke(origin),
                (int) pos.getMethod("getY").invoke(origin),
                (int) pos.getMethod("getZ").invoke(origin),
                data);
        directionalEffects.incrementAndGet();
      }
    } catch (ReflectiveOperationException failure) {
      decodeFailure = failure;
    }
    super.write(context, packet, promise);
  }

  void close() {
    channel.eventLoop().execute(() -> channel.pipeline().remove(this));
  }

  static final class Directional {
    final int x, y, z, data;

    Directional(int x, int y, int z, int data) {
      this.x = x;
      this.y = y;
      this.z = z;
      this.data = data;
    }
  }
}
