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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.velocitypowered.api.util.GameProfile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class TrustedTransferCookieTest {

  private static final byte[] SECRET = "forwarding-secret".getBytes(StandardCharsets.UTF_8);
  private static final long NOW = 1_800_000_000_000L;
  private static final long EXPIRES_AT = NOW + 30_000;
  private static final UUID UNIQUE_ID = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
  private static final String USERNAME = "Notch";
  private static final InetAddress ADDRESS = address(203, 0, 113, 7);
  private static final InetSocketAddress VIRTUAL_HOST =
      InetSocketAddress.createUnresolved("play.example.com", 25565);
  private static final GameProfile PROFILE = new GameProfile(UNIQUE_ID, USERNAME, List.of(
      new GameProfile.Property("textures", "a".repeat(600), "b".repeat(684)),
      new GameProfile.Property("unsigned", "value", "")));

  private static InetAddress address(final int... octets) {
    final byte[] bytes = new byte[octets.length];
    for (int i = 0; i < octets.length; i++) {
      bytes[i] = (byte) octets[i];
    }
    try {
      return InetAddress.getByAddress(bytes);
    } catch (UnknownHostException e) {
      throw new AssertionError(e);
    }
  }

  private static byte[] cookie() {
    return cookie(PROFILE.getProperties());
  }

  private static byte[] cookie(final List<GameProfile.Property> properties) {
    final byte[] cookie = TrustedTransferCookie.encode(SECRET, EXPIRES_AT, ADDRESS,
        new GameProfile(UNIQUE_ID, USERNAME, properties), VIRTUAL_HOST);
    assertNotNull(cookie);
    return cookie;
  }

  private static byte[] versionOneCookie() {
    final byte[] current = TrustedTransferCookie.encode(SECRET, EXPIRES_AT, ADDRESS, PROFILE, null);
    assertNotNull(current);
    final int virtualHostFlag = 1;
    final byte[] payload = Arrays.copyOf(current, current.length - 32 - virtualHostFlag);
    payload[0] = 1;
    try {
      final Mac derivation = Mac.getInstance("HmacSHA256");
      derivation.init(new SecretKeySpec(SECRET, "HmacSHA256"));
      final Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(
          derivation.doFinal("velcro:transfer".getBytes(StandardCharsets.UTF_8)), "HmacSHA256"));
      final byte[] signature = mac.doFinal(payload);
      final byte[] cookie = Arrays.copyOf(payload, payload.length + signature.length);
      System.arraycopy(signature, 0, cookie, payload.length, signature.length);
      return cookie;
    } catch (GeneralSecurityException e) {
      throw new AssertionError(e);
    }
  }

  private static TrustedTransferCookie.Accepted accepted(final byte[] cookie) {
    return assertInstanceOf(TrustedTransferCookie.Accepted.class,
        TrustedTransferCookie.verify(SECRET, cookie, NOW, USERNAME, UNIQUE_ID, ADDRESS));
  }

  private static void assertRejected(final String reason, final TrustedTransferCookie.Result result) {
    assertEquals(reason,
        assertInstanceOf(TrustedTransferCookie.Rejected.class, result).reason());
  }

  @Test
  void roundTripKeepsTheProfile() {
    final TrustedTransferCookie.Accepted accepted = accepted(cookie());

    assertEquals(EXPIRES_AT, accepted.expiresAt());
    assertEquals(UNIQUE_ID, accepted.profile().getId());
    assertEquals(USERNAME, accepted.profile().getName());
    assertEquals(2, accepted.profile().getProperties().size());
    for (int i = 0; i < 2; i++) {
      final GameProfile.Property expected = PROFILE.getProperties().get(i);
      final GameProfile.Property actual = accepted.profile().getProperties().get(i);
      assertEquals(expected.getName(), actual.getName());
      assertEquals(expected.getValue(), actual.getValue());
      assertEquals(expected.getSignature(), actual.getSignature());
    }
  }

  @Test
  void roundTripKeepsTheVirtualHost() {
    assertEquals(VIRTUAL_HOST, accepted(cookie()).virtualHost());
  }

  @Test
  void roundTripWorksWithoutVirtualHost() {
    final byte[] cookie = TrustedTransferCookie.encode(SECRET, EXPIRES_AT, ADDRESS, PROFILE, null);
    assertNotNull(cookie);

    assertNull(accepted(cookie).virtualHost());
  }

  @Test
  void acceptsVersionOneCookieWithoutVirtualHost() {
    final TrustedTransferCookie.Accepted accepted = accepted(versionOneCookie());

    assertEquals(UNIQUE_ID, accepted.profile().getId());
    assertEquals(2, accepted.profile().getProperties().size());
    assertNull(accepted.virtualHost());
  }

  @Test
  void roundTripWorksOverIpv6() {
    final InetAddress ipv6 = address(0x20, 0x01, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1);
    final byte[] cookie = TrustedTransferCookie.encode(SECRET, EXPIRES_AT, ipv6, PROFILE,
        VIRTUAL_HOST);

    assertInstanceOf(TrustedTransferCookie.Accepted.class,
        TrustedTransferCookie.verify(SECRET, cookie, NOW, USERNAME, UNIQUE_ID, ipv6));
  }

  @Test
  void everyCookieHasItsOwnNonce() {
    assertNotEquals(accepted(cookie()).nonce(), accepted(cookie()).nonce());
  }

  @Test
  void acceptsLoginWithoutUniqueId() {
    assertInstanceOf(TrustedTransferCookie.Accepted.class,
        TrustedTransferCookie.verify(SECRET, cookie(), NOW, USERNAME, null, ADDRESS));
  }

  @Test
  void rejectsTamperedPayload() {
    final byte[] original = cookie();
    for (int i = 0; i < original.length - 32; i++) {
      final byte[] tampered = original.clone();
      tampered[i] ^= 1;
      assertRejected("bad signature",
          TrustedTransferCookie.verify(SECRET, tampered, NOW, USERNAME, UNIQUE_ID, ADDRESS));
    }
  }

  @Test
  void rejectsTamperedSignature() {
    final byte[] original = cookie();
    for (int i = original.length - 32; i < original.length; i++) {
      final byte[] tampered = original.clone();
      tampered[i] ^= 1;
      assertRejected("bad signature",
          TrustedTransferCookie.verify(SECRET, tampered, NOW, USERNAME, UNIQUE_ID, ADDRESS));
    }
  }

  @Test
  void rejectsWrongKey() {
    final byte[] otherSecret = "another-secret".getBytes(StandardCharsets.UTF_8);

    assertRejected("bad signature",
        TrustedTransferCookie.verify(otherSecret, cookie(), NOW, USERNAME, UNIQUE_ID, ADDRESS));
  }

  @Test
  void rejectsExpired() {
    final byte[] cookie = cookie();

    assertInstanceOf(TrustedTransferCookie.Accepted.class, TrustedTransferCookie.verify(
        SECRET, cookie, EXPIRES_AT - 1, USERNAME, UNIQUE_ID, ADDRESS));
    assertRejected("expired", TrustedTransferCookie.verify(
        SECRET, cookie, EXPIRES_AT, USERNAME, UNIQUE_ID, ADDRESS));
    assertRejected("expired", TrustedTransferCookie.verify(
        SECRET, cookie, EXPIRES_AT + 60_000, USERNAME, UNIQUE_ID, ADDRESS));
  }

  @Test
  void rejectsWrongUsername() {
    assertRejected("wrong username",
        TrustedTransferCookie.verify(SECRET, cookie(), NOW, "jeb_", UNIQUE_ID, ADDRESS));
    assertRejected("wrong username",
        TrustedTransferCookie.verify(SECRET, cookie(), NOW, "notch", UNIQUE_ID, ADDRESS));
  }

  @Test
  void rejectsWrongUniqueId() {
    assertRejected("wrong uuid", TrustedTransferCookie.verify(
        SECRET, cookie(), NOW, USERNAME, UUID.randomUUID(), ADDRESS));
  }

  @Test
  void rejectsWrongAddress() {
    assertRejected("wrong address", TrustedTransferCookie.verify(
        SECRET, cookie(), NOW, USERNAME, UNIQUE_ID, address(203, 0, 113, 8)));
    assertRejected("wrong address", TrustedTransferCookie.verify(SECRET, cookie(), NOW, USERNAME,
        UNIQUE_ID, address(0x20, 0x01, 0x0d, 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 203, 0, 113, 7)));
  }

  @Test
  void rejectsTruncatedInput() {
    final byte[] original = cookie();
    for (int length = 0; length < original.length; length++) {
      final TrustedTransferCookie.Result result = TrustedTransferCookie.verify(
          SECRET, Arrays.copyOf(original, length), NOW, USERNAME, UNIQUE_ID, ADDRESS);
      assertInstanceOf(TrustedTransferCookie.Rejected.class, result, "length " + length);
    }
  }

  @Test
  void rejectsOversizedInput() {
    assertRejected("bad length", TrustedTransferCookie.verify(SECRET,
        new byte[TrustedTransferCookie.MAX_LENGTH + 1], NOW, USERNAME, UNIQUE_ID, ADDRESS));
  }

  @Test
  void doesNotEncodeOversizedProfile() {
    final GameProfile oversized = new GameProfile(UNIQUE_ID, USERNAME, List.of(
        new GameProfile.Property("textures", "a".repeat(TrustedTransferCookie.MAX_LENGTH), "")));

    assertNull(TrustedTransferCookie.encode(SECRET, EXPIRES_AT, ADDRESS, oversized, VIRTUAL_HOST));
  }

  @Test
  void encodesUpToTheCookieLimit() {
    final int overhead = cookie(List.of(new GameProfile.Property("textures", "", ""))).length;
    final int room = TrustedTransferCookie.MAX_LENGTH - overhead;
    final int lengthPrefixGrowth = 1;

    final byte[] largest = cookie(List.of(
        new GameProfile.Property("textures", "a".repeat(room - lengthPrefixGrowth), "")));
    assertEquals(TrustedTransferCookie.MAX_LENGTH, largest.length);
    accepted(largest);
    assertNull(TrustedTransferCookie.encode(SECRET, EXPIRES_AT, ADDRESS, new GameProfile(
        UNIQUE_ID, USERNAME, List.of(
            new GameProfile.Property("textures", "a".repeat(room - lengthPrefixGrowth + 1), ""))),
        VIRTUAL_HOST));
  }
}
