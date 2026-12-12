/*
 * SPDX-License-Identifier: MPL-2.0
 */
package app.logic;

import app.player.Album;

import java.util.List;

/** Result of loading a music library from disk or bundled resources. */
public record LoadResult(List<Album> albums, boolean usingMusicLibrary, List<String> bonusLocations) {}
