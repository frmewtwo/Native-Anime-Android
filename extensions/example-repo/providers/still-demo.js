/**
 * STILL Reference Extension (SDK v1.0.0)
 *
 * Deterministic example provider demonstrating the complete ES module contract,
 * strict Sub/Dub filtering, external subtitles, and authorized test media only.
 * Configure `baseUrl` via extension settings to point at your own authorized
 * JSON API server.
 */

const DEFAULT_FIXTURE_ANIME = {
  id: "demo-big-buck-bunny",
  anilist_id: 21,
  title: "STILL Reference Stream",
  season: 1,
  format: "TV",
  release_year: 1999,
};

const DEFAULT_EPISODES = [
  {
    id: "ep-1",
    number: 1,
    title: "Authorized Test Stream 1",
    thumbnail_url: null,
    has_sub: true,
    has_dub: true,
    release_info: "Demo Fixture",
  },
  {
    id: "ep-2",
    number: 2,
    title: "Authorized Test Stream 2",
    thumbnail_url: null,
    has_sub: true,
    has_dub: false,
    release_info: "Demo Fixture",
  },
];

let ctxSettings = {};

export default {
  async initialize(context) {
    ctxSettings = (context && context.settings) || {};
    __still.storage.set("sdkVersion", __still.sdkVersion);
    return { ok: true };
  },

  async searchAnime(query) {
    const q = String(query || "").trim().toLowerCase();
    if (!q || DEFAULT_FIXTURE_ANIME.title.toLowerCase().includes(q) || q.includes("one piece")) {
      return [
        {
          provider_id: "still.demo",
          provider_anime_id: DEFAULT_FIXTURE_ANIME.id,
          anilist_id: DEFAULT_FIXTURE_ANIME.anilist_id,
          title: DEFAULT_FIXTURE_ANIME.title,
          season: DEFAULT_FIXTURE_ANIME.season,
          format: DEFAULT_FIXTURE_ANIME.format,
          release_year: DEFAULT_FIXTURE_ANIME.release_year,
        },
      ];
    }
    return [];
  },

  async resolveAnime(metadata) {
    if (!metadata) return null;
    if (metadata.anilist_id && metadata.anilist_id === DEFAULT_FIXTURE_ANIME.anilist_id) {
      return {
        provider_id: "still.demo",
        provider_anime_id: DEFAULT_FIXTURE_ANIME.id,
        anilist_id: DEFAULT_FIXTURE_ANIME.anilist_id,
        title: metadata.title || DEFAULT_FIXTURE_ANIME.title,
        season: metadata.season || 1,
        format: metadata.format || "TV",
        release_year: metadata.release_year || 1999,
      };
    }
    if (String(metadata.title || "").toLowerCase().includes("still reference")) {
      return {
        provider_id: "still.demo",
        provider_anime_id: DEFAULT_FIXTURE_ANIME.id,
        anilist_id: metadata.anilist_id || null,
        title: DEFAULT_FIXTURE_ANIME.title,
        season: metadata.season || 1,
        format: metadata.format || "TV",
        release_year: metadata.release_year || 1999,
      };
    }
    return null;
  },

  async getEpisodes(anime) {
    if (!anime || anime.provider_anime_id !== DEFAULT_FIXTURE_ANIME.id) {
      return [];
    }
    return DEFAULT_EPISODES;
  },

  async getServers(episode) {
    const out = [
      { id: "primary-hls", name: "Primary HLS", audio: "Sub" },
    ];
    if (episode && episode.has_dub) {
      out.push({ id: "primary-dub", name: "Primary Dub MP4", audio: "Dub" });
    }
    return out;
  },

  async getStreams(episode, preferences) {
    if (!episode) return [];
    const audio = String((preferences && preferences.audio) || "Sub").toLowerCase();
    const base = String(ctxSettings.mediaBaseUrl || "https://test-streams.mux.dev");
    const sources = [
      {
        url: base.replace(/\/$/, "") + "/x36xhzz/x36xhzz.m3u8",
        transport: "hls",
        audio: "sub",
        server_id: "primary-hls",
        server_name: "Mux Reference HLS",
        quality: "Adaptive",
        headers: [],
        subtitles: [],
        expires_at_ms: null,
        refresh_token: null,
        can_refresh: false,
      },
    ];
    if (episode.has_dub) {
      sources.push({
        url: "https://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4",
        transport: "mp4",
        audio: "dub",
        server_id: "primary-dub",
        server_name: "Authorized MP4 Sample",
        quality: "720p",
        headers: [],
        subtitles: [],
        expires_at_ms: null,
        refresh_token: null,
        can_refresh: false,
      });
    }
    if (audio === "unknown" || audio === "") return sources;
    return sources.filter((s) => s.audio === audio);
  },

  async getSubtitles() {
    return [];
  },

  getSettings() {
    return [
      {
        key: "mediaBaseUrl",
        label: "Media base URL",
        description: "Authorized HTTPS HLS/MP4 base URL for demo playback.",
        type: "text",
        default_json: "\"https://test-streams.mux.dev\"",
        options: [],
      },
    ];
  },

  dispose() {
    ctxSettings = {};
  },
};
