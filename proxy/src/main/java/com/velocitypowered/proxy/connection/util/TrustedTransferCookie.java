/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.velocitypowered.proxy.connection.util;

import com.velocitypowered.api.util.GameProfile;
import com.velocitypowered.proxy.protocol.ProtocolUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import net.kyori.adventure.key.Key;
import org.checkerframework.checker.nullness.qual.Nullable;

/**
 * Cookie a proxy stores on a player right before transferring them to another proxy of the same
 * network. It vouches that the sending proxy authenticated the player, so the receiving proxy can
 * accept the transfer login without asking the session server again, which fails for a client
 * whose access token expired while it stayed online. It also carries the host the player first
 * connected with, which the transfer would otherwise replace with the host of the receiving proxy.
 *
 * <p>Layout: version byte, expiry in epoch millis, 16 byte nonce, remote address, player UUID,
 * username, profile properties and, from version 2 on, the virtual host, followed by an
 * HMAC-SHA256 over everything before it. The signing key is derived from the forwarding secret,
 * which the proxies of a network share.</p>
 */
public final class TrustedTransferCookie {
  public static final Key KEY = Key.key("velcro", "transfer");
  public static final int MAX_LENGTH = 5120;

  private static final byte VERSION = 2;
  private static final byte VERSION_WITHOUT_VIRTUAL_HOST = 1;
  private static final int MAX_HOST_LENGTH = 255;
  private static final String ALGORITHM = "HmacSHA256";
  private static final int SIGNATURE_LENGTH = 32;
  private static final byte[] KEY_LABEL = "velcro:transfer".getBytes(StandardCharsets.UTF_8);
  private static final SecureRandom RANDOM = new SecureRandom();

  private TrustedTransferCookie() {
    throw new AssertionError();
  }

  /**
   * Encodes and signs a cookie for a player.
   *
   * @param virtualHost the host the player connected with, if known
   * @return the cookie, or {@code null} if the profile does not fit in {@link #MAX_LENGTH}
   */
  public static byte @Nullable [] encode(final byte[] forwardingSecret, final long expiresAt,
      final InetAddress address, final GameProfile profile,
      final @Nullable InetSocketAddress virtualHost) {
    final ByteBuf buf = Unpooled.buffer();
    try {
      buf.writeByte(VERSION);
      buf.writeLong(expiresAt);
      ProtocolUtils.writeUuid(buf, new UUID(RANDOM.nextLong(), RANDOM.nextLong()));
      ProtocolUtils.writeByteArray(buf, address.getAddress());
      ProtocolUtils.writeUuid(buf, profile.getId());
      ProtocolUtils.writeString(buf, profile.getName());
      ProtocolUtils.writeProperties(buf, profile.getProperties());
      buf.writeBoolean(virtualHost != null);
      if (virtualHost != null) {
        ProtocolUtils.writeString(buf, virtualHost.getHostString());
        buf.writeShort(virtualHost.getPort());
      }
      if (buf.readableBytes() + SIGNATURE_LENGTH > MAX_LENGTH) {
        return null;
      }
      final byte[] payload = ByteBufUtil.getBytes(buf);
      buf.writeBytes(sign(forwardingSecret, payload, payload.length));
      return ByteBufUtil.getBytes(buf);
    } finally {
      buf.release();
    }
  }

  /**
   * Checks a cookie a client presented against the login it arrived with.
   *
   * @param now the current time in epoch millis
   * @param username the username of the login
   * @param uniqueId the UUID the client claimed in its login, if any
   * @param address the remote address of the login
   */
  public static Result verify(final byte[] forwardingSecret, final byte[] cookie, final long now,
      final String username, final @Nullable UUID uniqueId, final InetAddress address) {
    if (cookie.length <= SIGNATURE_LENGTH || cookie.length > MAX_LENGTH) {
      return new Rejected("bad length");
    }
    final int payloadLength = cookie.length - SIGNATURE_LENGTH;
    final byte[] signature = Arrays.copyOfRange(cookie, payloadLength, cookie.length);
    if (!MessageDigest.isEqual(sign(forwardingSecret, cookie, payloadLength), signature)) {
      return new Rejected("bad signature");
    }

    final ByteBuf buf = Unpooled.wrappedBuffer(cookie, 0, payloadLength);
    try {
      // A proxy still on the build before the virtual host was added sends version 1 during the
      // roll that introduces version 2.
      final byte version = buf.readByte();
      if (version != VERSION && version != VERSION_WITHOUT_VIRTUAL_HOST) {
        return new Rejected("unknown version");
      }
      final long expiresAt = buf.readLong();
      final UUID nonce = ProtocolUtils.readUuid(buf);
      final byte[] cookieAddress = ProtocolUtils.readByteArray(buf, 16);
      final UUID cookieUniqueId = ProtocolUtils.readUuid(buf);
      final String cookieUsername = ProtocolUtils.readString(buf, 16);
      final List<GameProfile.Property> properties = ProtocolUtils.readProperties(buf);
      final InetSocketAddress virtualHost = version == VERSION && buf.readBoolean()
          ? InetSocketAddress.createUnresolved(
              ProtocolUtils.readString(buf, MAX_HOST_LENGTH), buf.readUnsignedShort())
          : null;

      if (now >= expiresAt) {
        return new Rejected("expired");
      }
      if (!cookieUsername.equals(username)) {
        return new Rejected("wrong username");
      }
      if (uniqueId != null && !cookieUniqueId.equals(uniqueId)) {
        return new Rejected("wrong uuid");
      }
      if (!Arrays.equals(cookieAddress, address.getAddress())) {
        return new Rejected("wrong address");
      }
      return new Accepted(new GameProfile(cookieUniqueId, cookieUsername, properties), nonce,
          expiresAt, virtualHost);
    } catch (RuntimeException e) {
      return new Rejected("malformed");
    } finally {
      buf.release();
    }
  }

  private static byte[] sign(final byte[] forwardingSecret, final byte[] data, final int length) {
    try {
      final Mac derivation = Mac.getInstance(ALGORITHM);
      derivation.init(new SecretKeySpec(forwardingSecret, ALGORITHM));
      final Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(new SecretKeySpec(derivation.doFinal(KEY_LABEL), ALGORITHM));
      mac.update(data, 0, length);
      return mac.doFinal();
    } catch (final InvalidKeyException | NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  /**
   * The outcome of verifying a cookie.
   */
  public sealed interface Result permits Accepted, Rejected {
  }

  /**
   * A cookie that vouches for the login it arrived with. The nonce still has to be claimed.
   */
  public record Accepted(GameProfile profile, UUID nonce, long expiresAt,
      @Nullable InetSocketAddress virtualHost) implements Result {
  }

  /**
   * A cookie that does not vouch for the login it arrived with.
   */
  public record Rejected(String reason) implements Result {
  }
}
