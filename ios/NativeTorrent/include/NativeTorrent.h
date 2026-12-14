#ifndef MYAUDIOBOOKS_NATIVE_TORRENT_H
#define MYAUDIOBOOKS_NATIVE_TORRENT_H
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
typedef struct MBTorrentEngine MBTorrentEngine;
MBTorrentEngine *mb_torrent_create_verifier(char *error, size_t capacity);
typedef struct { int32_t index; int64_t bytes; char *path; } MBTorrentFile;
typedef struct {
    char *name; char *info_hash; uint8_t *torrent_data; size_t torrent_size;
    MBTorrentFile *files; size_t file_count; char **peer_hints; size_t peer_count;
} MBTorrentMetadata;
typedef struct {
    int64_t total_bytes, selected_bytes, selected_completed_bytes, downloaded_bytes;
    int64_t wanted_done_bytes, wanted_total_bytes;
    int32_t verified_complete, checking_saved_pieces;
} MBTorrentProgress;
/* Sanitized discovery counters only; no tracker URL, peer address or magnet text. */
typedef struct {
    int32_t peers, dht_nodes, tracker_replies, tracker_failures, listen_failures;
    int32_t listen_failure_kind; /* 0=none,1=permission,2=address in use,3=other */
    int32_t dht_failures;
} MBTorrentDiscoveryStatus;
int32_t mb_torrent_metadata_status(MBTorrentEngine *, MBTorrentDiscoveryStatus *, char *, size_t);
/* All calls serialized by the Swift worker queue. No native callbacks into Swift. */
MBTorrentEngine *mb_torrent_create(int32_t allow_local_fixture, char *error, size_t capacity);
void mb_torrent_destroy(MBTorrentEngine *engine);
int32_t mb_torrent_metadata_start(MBTorrentEngine *, const char *magnet, const char *directory, char *, size_t);
/* 0=pending,1=ready,negative=fixed failure. Caller owns ready result. */
int32_t mb_torrent_metadata_poll(MBTorrentEngine *, MBTorrentMetadata **result, char *, size_t);
int32_t mb_torrent_download_start(MBTorrentEngine *, const uint8_t *, size_t, const char *expected_hash,
    const char *directory, const char *resume_file, const char *magnet, const char *const *peer_hints, size_t peer_count,
    const int32_t *selected, size_t selected_count, char *, size_t);
int32_t mb_torrent_poll(MBTorrentEngine *, MBTorrentProgress *, char *, size_t);
/* Flushes atomic resume state, removes handle, waits for removal before returning. */
int32_t mb_torrent_pause(MBTorrentEngine *, char *, size_t);
void mb_torrent_metadata_free(MBTorrentMetadata *result);
/* Deterministic contract probes without sessions or production routing changes. */
int32_t mb_torrent_destination_allowed_for_test(const char *address);
int32_t mb_torrent_tracker_tiers_for_test(int32_t *tiers, size_t capacity);
int32_t mb_torrent_dht_cache_contract_for_test(void);
/* Private dependency hooks: configure context before network, expected host before handshake. */
int myaudiobooks_install_https_trust(void *context);
int myaudiobooks_set_https_expected_host(void *ssl, const char *hostname);
/* Production callback path diagnostic, using DER certificates, never arbitrary trust overrides. */
int64_t mb_torrent_trust_error_for_test(void);
int32_t mb_torrent_verify_chain_for_test(const uint8_t *const *der, const size_t *lengths, size_t count,
    const char *hostname, const uint8_t *anchor, size_t anchor_length);
#ifdef __cplusplus
}
#endif
#endif
