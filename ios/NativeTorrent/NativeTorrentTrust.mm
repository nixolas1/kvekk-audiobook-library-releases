#include "NativeTorrent.h"
#include <Security/Security.h>
#include <Foundation/Foundation.h>
#include <openssl/ssl.h>
#include <openssl/x509.h>
#include <string>
#include <mutex>
#include <cstring>
#include <stdexcept>

namespace {
thread_local int64_t trustFailure = 0;
std::once_flag indexOnce;
int expectedHostIndex = -1;
void freeHost(void *, void *pointer, CRYPTO_EX_DATA *, int, long, void *) { delete static_cast<std::string *>(pointer); }
int hostIndex() {
    std::call_once(indexOnce, [] { expectedHostIndex = SSL_get_ex_new_index(0, nullptr, nullptr, nullptr, freeHost); });
    return expectedHostIndex;
}
bool validHost(const char *value) {
    if (!value) return false;
    const size_t length = strnlen(value, 254);
    if (!length || length > 253) return false;
    for (size_t i = 0; i < length; ++i) {
        unsigned char c = value[i];
        if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '.' || c == ':')) return false;
    }
    return true;
}
bool evaluate(NSArray *certificates, const char *hostname, NSData *testAnchor) {
    if (!validHost(hostname) || !certificates.count || certificates.count > 16) return false;
    NSString *host = [NSString stringWithUTF8String:hostname];
    if (!host) return false;
    SecPolicyRef policy = SecPolicyCreateSSL(true, (__bridge CFStringRef)host);
    if (!policy) return false;
    SecTrustRef trust = nullptr;
    OSStatus created = SecTrustCreateWithCertificates((__bridge CFArrayRef)certificates, policy, &trust);
    CFRelease(policy);
    if (created != errSecSuccess || !trust) return false;
    bool accepted = false;
    if (testAnchor) {
        SecCertificateRef anchor = SecCertificateCreateWithData(nullptr, (__bridge CFDataRef)testAnchor);
        if (!anchor) { CFRelease(trust); return false; }
        NSArray *anchors = @[(__bridge id)anchor];
        OSStatus installed = SecTrustSetAnchorCertificates(trust, (__bridge CFArrayRef)anchors);
        CFRelease(anchor);
        if (installed != errSecSuccess || SecTrustSetAnchorCertificatesOnly(trust, true) != errSecSuccess) { CFRelease(trust); return false; }
    }
    // Peer provides a complete chain; do not initiate an unrelated certificate download in this callback.
    SecTrustSetNetworkFetchAllowed(trust, false);
    CFErrorRef error = nullptr;
    accepted = SecTrustEvaluateWithError(trust, &error);
    trustFailure = error ? CFErrorGetCode(error) : 0;
    if (error) CFRelease(error);
    CFRelease(trust);
    return accepted;
}
id certificate(X509 *value) {
    if (!value) return nil;
    const int length = i2d_X509(value, nullptr);
    if (length <= 0 || length > 1024 * 1024) return nil;
    NSMutableData *der = [NSMutableData dataWithLength:static_cast<NSUInteger>(length)];
    unsigned char *pointer = static_cast<unsigned char *>(der.mutableBytes);
    if (i2d_X509(value, &pointer) != length) return nil;
    SecCertificateRef result = SecCertificateCreateWithData(nullptr, (__bridge CFDataRef)der);
    return result ? CFBridgingRelease(result) : nil;
}
int verify(X509_STORE_CTX *store, void *testAnchorContext) noexcept {
    @autoreleasepool {
        try {
            SSL *ssl = static_cast<SSL *>(X509_STORE_CTX_get_ex_data(store, SSL_get_ex_data_X509_STORE_CTX_idx()));
            if (!ssl || hostIndex() < 0) return 0;
            auto *host = static_cast<std::string *>(SSL_get_ex_data(ssl, hostIndex()));
            if (!host || !validHost(host->c_str())) return 0;
            id leaf = certificate(X509_STORE_CTX_get0_cert(store));
            if (!leaf) return 0;
            NSMutableArray *chain = [NSMutableArray arrayWithObject:leaf];
            STACK_OF(X509) *untrusted = X509_STORE_CTX_get0_untrusted(store);
            const int count = untrusted ? sk_X509_num(untrusted) : 0;
            if (count > 16) return 0;
            for (int i = 0; i < count; ++i) {
                X509 *entry = sk_X509_value(untrusted, i);
                if (entry == X509_STORE_CTX_get0_cert(store)) continue;
                id item = certificate(entry); if (!item) return 0; [chain addObject:item];
            }
            const bool success = evaluate(chain, host->c_str(), (__bridge NSData *)testAnchorContext);
            X509_STORE_CTX_set_error(store, success ? X509_V_OK : X509_V_ERR_APPLICATION_VERIFICATION);
            return success ? 1 : 0;
        } catch (...) { X509_STORE_CTX_set_error(store, X509_V_ERR_APPLICATION_VERIFICATION); return 0; }
    }
}
}
extern "C" int myaudiobooks_install_https_trust(void *context) {
    try {
        if (!context || hostIndex() < 0) return 0;
        SSL_CTX_set_cert_verify_callback(static_cast<SSL_CTX *>(context), verify, nullptr);
        return 1;
    } catch (...) { return 0; }
}
extern "C" int myaudiobooks_set_https_expected_host(void *connection, const char *hostname) {
    try {
        if (!connection || !validHost(hostname) || hostIndex() < 0) return 0;
        auto *ssl = static_cast<SSL *>(connection);
        auto *host = new std::string(hostname);
        auto *old = static_cast<std::string *>(SSL_get_ex_data(ssl, hostIndex()));
        if (SSL_set_ex_data(ssl, hostIndex(), host) != 1) { delete host; return 0; }
        delete old; return 1;
    } catch (...) { return 0; }
}
extern "C" int32_t mb_torrent_verify_chain_for_test(const uint8_t *const *der, const size_t *lengths, size_t count,
    const char *hostname, const uint8_t *anchor, size_t anchorLength) {
    @autoreleasepool {
        SSL_CTX *context = nullptr; SSL *ssl = nullptr; X509_STORE *roots = nullptr;
        X509_STORE_CTX *store = nullptr; STACK_OF(X509) *certs = nullptr;
        int32_t result = 0;
        try {
            if (!der || !lengths || !count || count > 16) return 0;
            context = SSL_CTX_new(TLS_client_method());
            if (!context || !myaudiobooks_install_https_trust(context)) throw std::runtime_error("test trust initialization failed");
            ssl = SSL_new(context);
            if (!ssl || !myaudiobooks_set_https_expected_host(ssl, hostname)) throw std::runtime_error("test host initialization failed");
            certs = sk_X509_new_null();
            for (size_t i = 0; i < count; ++i) {
                if (!der[i] || !lengths[i] || lengths[i] > 1024 * 1024) throw std::runtime_error("test certificate invalid");
                const unsigned char *cursor = der[i];
                X509 *cert = d2i_X509(nullptr, &cursor, static_cast<long>(lengths[i]));
                if (!cert) throw std::runtime_error("test certificate invalid");
                sk_X509_push(certs, cert);
            }
            roots = X509_STORE_new(); store = X509_STORE_CTX_new();
            if (!roots || !store || X509_STORE_CTX_init(store, roots, sk_X509_value(certs, 0), certs) != 1) throw std::runtime_error("test store invalid");
            X509_STORE_CTX_set_ex_data(store, SSL_get_ex_data_X509_STORE_CTX_idx(), ssl);
            NSData *testAnchor = anchor && anchorLength ? [NSData dataWithBytes:anchor length:anchorLength] : nil;
            // Same callback, host ex_data and DER-chain conversion as production; only this offline
            // helper can inject an anchor. The network installer always supplies nullptr.
            result = verify(store, (__bridge void *)testAnchor);
        } catch (...) { result = 0; }
        if (store) X509_STORE_CTX_free(store); if (roots) X509_STORE_free(roots);
        if (certs) sk_X509_pop_free(certs, X509_free);
        if (ssl) SSL_free(ssl); if (context) SSL_CTX_free(context);
        return result;
    }
}

extern "C" int64_t mb_torrent_trust_error_for_test() { return trustFailure; }
