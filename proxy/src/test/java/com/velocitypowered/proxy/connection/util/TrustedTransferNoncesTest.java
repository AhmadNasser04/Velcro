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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class TrustedTransferNoncesTest {

  private static final long NOW = 1_800_000_000_000L;

  @Test
  void nonceIsClaimedOnce() {
    final TrustedTransferNonces nonces = new TrustedTransferNonces();
    final UUID nonce = UUID.randomUUID();

    assertTrue(nonces.claim(nonce, NOW + 30_000, NOW));
    assertFalse(nonces.claim(nonce, NOW + 30_000, NOW + 1));
    assertFalse(nonces.claim(nonce, NOW + 30_000, NOW + 29_999));
  }

  @Test
  void noncesAreIndependent() {
    final TrustedTransferNonces nonces = new TrustedTransferNonces();

    assertTrue(nonces.claim(UUID.randomUUID(), NOW + 30_000, NOW));
    assertTrue(nonces.claim(UUID.randomUUID(), NOW + 30_000, NOW));
  }

  @Test
  void nonceIsForgottenOnceItsCookieExpired() {
    final TrustedTransferNonces nonces = new TrustedTransferNonces();
    final UUID nonce = UUID.randomUUID();

    assertTrue(nonces.claim(nonce, NOW + 30_000, NOW));
    assertTrue(nonces.claim(nonce, NOW + 90_000, NOW + 30_000));
  }
}
