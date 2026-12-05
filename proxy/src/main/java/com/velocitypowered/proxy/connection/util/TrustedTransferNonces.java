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

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Remembers the nonce of every accepted {@link TrustedTransferCookie} until the cookie expires,
 * so that a cookie logs a player in only once on this proxy.
 */
public final class TrustedTransferNonces {

  private final Map<UUID, Long> expiries = new ConcurrentHashMap<>();

  /**
   * Claims the nonce of a verified cookie.
   *
   * @return {@code false} if the nonce was claimed before
   */
  public boolean claim(final UUID nonce, final long expiresAt, final long now) {
    expiries.values().removeIf(expiry -> expiry <= now);
    return expiries.putIfAbsent(nonce, expiresAt) == null;
  }
}
