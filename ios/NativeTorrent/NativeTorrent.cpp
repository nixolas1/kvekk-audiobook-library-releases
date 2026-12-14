#include "NativeTorrent.h"
#include <libtorrent/session.hpp>
#include <libtorrent/bdecode.hpp>
#include <libtorrent/session_params.hpp>
#include <libtorrent/settings_pack.hpp>
#include <libtorrent/torrent_info.hpp>
#include <libtorrent/torrent_handle.hpp>
#include <libtorrent/torrent_status.hpp>
#include <libtorrent/torrent_flags.hpp>
#include <libtorrent/magnet_uri.hpp>
#include <libtorrent/read_resume_data.hpp>
#include <libtorrent/write_resume_data.hpp>
#include <libtorrent/create_torrent.hpp>
#include <libtorrent/alert_types.hpp>
#include <libtorrent/peer_info.hpp>
#include <libtorrent/file_storage.hpp>
#include <libtorrent/address.hpp>
#include <libtorrent/ip_filter.hpp>
#include <algorithm>
#include <chrono>
#include <cstring>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <set>
#include <optional>
#include <map>
#include <mutex>
#include <boost/system/error_code.hpp>
#include <thread>
#include <fcntl.h>
#include <unistd.h>
#include <sys/stat.h>
#include <CoreFoundation/CoreFoundation.h>

namespace lt = libtorrent;
namespace fs = std::filesystem;
namespace {
constexpr size_t metadataLimit = 8 * 1024 * 1024;
constexpr int64_t fileLimit = 16LL * 1024 * 1024 * 1024;
struct Failure { int code; const char *message; };
void require(bool condition, int code, const char *message) { if (!condition) throw Failure{code,message}; }
void message(char *out, size_t capacity, const char *value) { if (out && capacity) { std::strncpy(out,value,capacity-1);out[capacity-1]=0; } }
int fail(char *out,size_t capacity,int code,const char *value) { message(out,capacity,value);return code; }
std::string hash(lt::info_hash_t const& value) {
    require(value.has_v1(),-3,"Only BTIH torrent identities are supported");
    const char *digits="0123456789abcdef";std::string result;
    for (int i=0;i<20;++i) { unsigned char byte=value.v1[i];result+=digits[byte>>4];result+=digits[byte&15]; }
    return result;
}
bool safePath(std::string const& path) {
    if (path.empty() || path.size()>4096 || path[0]=='/' || path.find('\\')!=std::string::npos) return false;
    for (unsigned char c:path) if (c<32 || c==127) return false;
    fs::path p(path);if(p.is_absolute())return false;
    for(auto const& part:p) if(part==".." || part=="." || part.empty())return false;
    return true;
}
// Insert before validate(), with libtorrent/bdecode.hpp included.
std::string canonicalPath(std::string const& path) {
    require(safePath(path),-4,"Unsafe original torrent path");
    CFStringRef raw=CFStringCreateWithBytes(nullptr,reinterpret_cast<const UInt8*>(path.data()),path.size(),kCFStringEncodingUTF8,false);
    require(raw,-4,"Torrent path is not valid UTF-8");
    CFMutableStringRef value=CFStringCreateMutableCopy(nullptr,0,raw);CFRelease(raw);
    require(value,-4,"Cannot normalize torrent path");
    CFStringNormalize(value,kCFStringNormalizationFormC);CFStringFold(value,kCFCompareCaseInsensitive,nullptr);
    std::vector<char> bytes(size_t(CFStringGetMaximumSizeForEncoding(CFStringGetLength(value),kCFStringEncodingUTF8))+1);
    bool converted=CFStringGetCString(value,bytes.data(),bytes.size(),kCFStringEncodingUTF8);CFRelease(value);
    require(converted,-4,"Cannot normalize torrent path");return bytes.data();
}
void insertPath(std::set<std::string>& paths,std::string const& raw) {
    auto path=canonicalPath(raw);
    auto next=paths.lower_bound(path);
    require(next==paths.end() || (*next!=path && next->rfind(path+"/",0)!=0),-4,"Torrent contains conflicting original paths");
    // An ancestor can sort earlier than another non-ancestor; inspect each slash prefix.
    for(size_t at=path.find('/');at!=std::string::npos;at=path.find('/',at+1))
        require(!paths.count(path.substr(0,at)),-4,"Torrent contains conflicting original paths");
    paths.insert(path);
}
std::string originalComponent(lt::bdecode_node const& node) {
    require(node.type()==lt::bdecode_node::string_t,-4,"Invalid original torrent path");
    auto view=node.string_value();std::string component(view.data(),view.size());
    require(component.find('/')==std::string::npos && component.find('\0')==std::string::npos && safePath(component),-4,"Unsafe original torrent path");
    canonicalPath(component);return component;
}
void validateRawInfo(lt::torrent_info const& info) {
    auto bytes=info.info_section();require(!bytes.empty()&&bytes.size()<=metadataLimit,-3,"Invalid original torrent metadata");
    lt::error_code ec;auto root=lt::bdecode(bytes,ec);require(!ec&&root.type()==lt::bdecode_node::dict_t,-3,"Invalid original torrent metadata");
    auto name=root.dict_find_string("name.utf-8");if(!name)name=root.dict_find_string("name");
    auto base=originalComponent(name);std::set<std::string> paths;
    auto files=root.dict_find_list("files");
    if(!files){insertPath(paths,base);return;}
    require(files.list_size()>0&&files.list_size()<=10000,-3,"Unsupported original file count");
    for(int i=0;i<files.list_size();++i) {
        auto file=files.list_at(i);require(file.type()==lt::bdecode_node::dict_t,-3,"Invalid original file entry");
        auto attr=file.dict_find_string_value("attr");
        require(attr.find('l')==lt::string_view::npos&&!file.dict_find("symlink path"),-4,"Torrent symlinks are unsupported");
        auto components=file.dict_find_list("path.utf-8");if(!components)components=file.dict_find_list("path");
        require(components&&components.list_size()>0&&components.list_size()<=100,-4,"Invalid original torrent path");
        std::string path=base;for(int j=0;j<components.list_size();++j)path+="/"+originalComponent(components.list_at(j));
        insertPath(paths,path);
    }
}

void validate(lt::torrent_info const& info) {
    validateRawInfo(info);
    auto const& files=info.files(); require(files.num_files()>0 && files.num_files()<=10000,-3,"Unsupported torrent file count");
    std::set<std::string> paths;
    for(auto index:files.file_range()) {
        require(!(files.file_flags(index)&lt::file_storage::flag_symlink),-4,"Torrent symlinks are unsupported");
        if(files.pad_file_at(index))continue;
        require(safePath(files.file_path(index)),-4,"Unsafe torrent file path");
        auto path=files.file_path(index);
        CFStringRef raw=CFStringCreateWithBytes(nullptr,reinterpret_cast<const UInt8*>(path.data()),path.size(),kCFStringEncodingUTF8,false);
        require(raw,-4,"Torrent path is not valid UTF-8");
        CFMutableStringRef normalized=CFStringCreateMutableCopy(nullptr,0,raw);CFRelease(raw);
        require(normalized,-4,"Cannot validate torrent path");
        CFStringNormalize(normalized,kCFStringNormalizationFormC);CFStringFold(normalized,kCFCompareCaseInsensitive,nullptr);
        std::vector<char> key(size_t(CFStringGetMaximumSizeForEncoding(CFStringGetLength(normalized),kCFStringEncodingUTF8))+1);
        bool converted=CFStringGetCString(normalized,key.data(),key.size(),kCFStringEncodingUTF8);CFRelease(normalized);
        require(converted,-4,"Cannot normalize torrent path");
        std::string canonical(key.data());
        for(auto const& existing:paths) {
            require(existing!=canonical && existing.rfind(canonical+"/",0)!=0 && canonical.rfind(existing+"/",0)!=0,
                -4,"Torrent contains conflicting file paths");
        }
        paths.insert(canonical);
        require(files.file_size(index)>0 && files.file_size(index)<=fileLimit,-3,"Unsupported torrent file size");
    }
}
void validateDestination(lt::torrent_info const& info, fs::path const& directory) {
    fs::create_directories(directory);
    const auto base=fs::weakly_canonical(fs::absolute(directory));
    for(auto index:info.files().file_range()) {
        if(info.files().pad_file_at(index))continue;
        auto path=fs::weakly_canonical(base/info.files().file_path(index));
        auto relative=path.lexically_relative(base);
        require(!relative.empty() && safePath(relative.generic_string()),-4,"Torrent destination escapes staging");
        std::error_code ec;auto status=fs::symlink_status(path,ec);
        require(ec || status.type()==fs::file_type::not_found || fs::is_regular_file(status),-4,"Torrent destination is not a regular file");
    }
}
std::vector<char> read(fs::path const& path) {
    std::error_code ec;auto size=fs::file_size(path,ec);if(ec || size>metadataLimit)return {};
    std::ifstream stream(path,std::ios::binary);return std::vector<char>((std::istreambuf_iterator<char>(stream)),{});
}
void atomicWrite(fs::path const& path,std::vector<char> const& data) {
    fs::create_directories(path.parent_path());auto tmp=path;tmp+=".tmp";
    int descriptor=::open(tmp.c_str(),O_WRONLY|O_CREAT|O_TRUNC|O_NOFOLLOW,0600);require(descriptor>=0,-5,"Cannot save torrent resume state");
    bool good=true;size_t offset=0;
    while(offset<data.size()) { ssize_t count=::write(descriptor,data.data()+offset,data.size()-offset);if(count<=0){good=false;break;}offset+=size_t(count); }
    if(::fsync(descriptor)!=0)good=false;::close(descriptor);
    if(!good || ::rename(tmp.c_str(),path.c_str())!=0) {::unlink(tmp.c_str());throw Failure{-5,"Cannot save torrent resume state"};}
    int parent=::open(path.parent_path().c_str(),O_RDONLY);if(parent>=0){::fsync(parent);::close(parent);}
}
char *copy(std::string const& value) { char *out=static_cast<char*>(std::malloc(value.size()+1));if(!out)throw std::bad_alloc();std::memcpy(out,value.c_str(),value.size()+1);return out; }
std::string endpoint(lt::tcp::endpoint const& peer) { auto address=peer.address().to_string();return (peer.address().is_v6()?"["+address+"]":address)+":"+std::to_string(peer.port()); }
std::optional<lt::tcp::endpoint> parseEndpoint(char const* raw) {
    if(!raw || std::strlen(raw)>128)return {};
    std::string text(raw);auto colon=text.rfind(':');if(colon==std::string::npos)return {};
    auto address=text.substr(0,colon);if(address.size()>1 && address.front()=='[' && address.back()==']')address=address.substr(1,address.size()-2);
    try {int port=std::stoi(text.substr(colon+1));if(port<1 || port>65535)return {};lt::error_code ec;auto ip=lt::make_address(address,ec);if(ec)return {};return lt::tcp::endpoint(ip,static_cast<unsigned short>(port));}catch(...){return {};}
}
}
namespace {
// Process-local routing cache only. No torrent/account settings or disk persistence.
class DhtStateCache {
    std::mutex mutex;
    std::vector<char> bytes;
public:
    static constexpr size_t limit=2*1024*1024;
    bool store(std::vector<char> const& incoming,bool localFixture) {
        if(localFixture || incoming.empty() || incoming.size()>limit)return false;
        std::lock_guard<std::mutex> guard(mutex);bytes=incoming;return true;
    }
    std::vector<char> load(bool localFixture) {
        if(localFixture)return {};
        std::lock_guard<std::mutex> guard(mutex);return bytes;
    }
};
DhtStateCache& productionDhtCache() { static DhtStateCache cache;return cache; }
// Applied by libtorrent after resolution, including HTTP redirect targets.
// Exclude special-use IPv4 and permit only global unicast IPv6, excluding
// special assignments, documentation and transition networks.
void restrictDestinations(lt::ip_filter& filter) {
    auto block = [&](char const* first, char const* last) {
        filter.add_rule(lt::make_address(first), lt::make_address(last), lt::ip_filter::blocked);
    };
    block("0.0.0.0", "0.255.255.255");
    block("10.0.0.0", "10.255.255.255");
    block("100.64.0.0", "100.127.255.255");
    block("127.0.0.0", "127.255.255.255");
    block("169.254.0.0", "169.254.255.255");
    block("172.16.0.0", "172.31.255.255");
    block("192.0.0.0", "192.0.0.255");
    block("192.0.2.0", "192.0.2.255");
    block("192.88.99.0", "192.88.99.255");
    block("192.168.0.0", "192.168.255.255");
    block("198.18.0.0", "198.19.255.255");
    block("198.51.100.0", "198.51.100.255");
    block("203.0.113.0", "203.0.113.255");
    block("224.0.0.0", "255.255.255.255");
    block("::", "1fff:ffff:ffff:ffff:ffff:ffff:ffff:ffff");
    block("2001::", "2001:1ff:ffff:ffff:ffff:ffff:ffff:ffff");
    block("2001:db8::", "2001:db8:ffff:ffff:ffff:ffff:ffff:ffff");
    block("2002::", "2002:ffff:ffff:ffff:ffff:ffff:ffff:ffff");
    block("3fff::", "3fff:fff:ffff:ffff:ffff:ffff:ffff:ffff");
    block("4000::", "ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff");
}

void restrictTorrent(lt::add_torrent_params& params) {
    // Resume data can carry its own flags and locators. Only trackers and
    // filtered peers are needed for discovery, never magnet-provided web seeds.
    params.flags |= lt::torrent_flags::apply_ip_filter | lt::torrent_flags::deprecated_override_web_seeds;
    params.url_seeds.clear();
    params.http_seeds.clear();
    params.dht_nodes.clear();
}

void mergeSuppliedTrackers(lt::add_torrent_params &params,lt::add_torrent_params const& supplied) {
    auto oldTrackers=std::move(params.trackers);auto oldTiers=std::move(params.tracker_tiers);
    params.trackers.clear();params.tracker_tiers.clear();std::set<std::string> seen;
    int lastSupplied=-1;
    for(size_t index=0;index<supplied.trackers.size();++index) {
        if(!seen.insert(supplied.trackers[index]).second)continue;
        int tier=std::clamp(index<supplied.tracker_tiers.size()?supplied.tracker_tiers[index]:int(std::min(index,size_t(255))),0,255);
        params.trackers.push_back(supplied.trackers[index]);params.tracker_tiers.push_back(tier);lastSupplied=std::max(lastSupplied,tier);
    }
    // Resume-only trackers remain after the caller's supplied order. Preserve their
    // relative tier grouping, normalizing malformed/missing tiers before use.
    int offset=std::min(255,lastSupplied+1);
    for(size_t index=0;index<oldTrackers.size();++index) {
        if(!seen.insert(oldTrackers[index]).second)continue;
        int tier=std::clamp(index<oldTiers.size()?oldTiers[index]:0,0,255);
        params.trackers.push_back(oldTrackers[index]);params.tracker_tiers.push_back(std::min(255,offset+tier));
    }
}
}

struct MBTorrentEngine {
    std::unique_ptr<lt::session> session;
    lt::torrent_handle handle;
    std::shared_ptr<lt::torrent_info const> info;
    fs::path resume;
    std::set<int> selected;
    std::string expectedHash;
    MBTorrentDiscoveryStatus discovery{};
    std::map<std::string,int> dhtNodeTables;
    std::chrono::steady_clock::time_point lastDhtStats=std::chrono::steady_clock::time_point::min();
    void resetDiscovery() { discovery={};dhtNodeTables.clear();lastDhtStats=std::chrono::steady_clock::time_point::min(); }
    static void increment(int32_t &value) { if(value<1000000)++value; }
    bool checked=false,metadataMode=false,savePending=false,saveComplete=false,failed=false,localFixture=false,offlineVerification=false;
    std::chrono::steady_clock::time_point lastSave=std::chrono::steady_clock::now();
    explicit MBTorrentEngine(bool local,bool offline=false):localFixture(local),offlineVerification(offline) { ensureSession(); }
    void ensureSession() {
        if(session)return;
        lt::settings_pack settings;
        settings.set_int(lt::settings_pack::active_downloads,1);settings.set_int(lt::settings_pack::active_seeds,0);
        settings.set_bool(lt::settings_pack::announce_to_all_tiers,true);
        settings.set_bool(lt::settings_pack::validate_https_trackers,true);
        settings.set_bool(lt::settings_pack::apply_ip_filter_to_trackers,true);
        settings.set_bool(lt::settings_pack::apply_filter_to_dht,true);
        settings.set_bool(lt::settings_pack::enable_lsd,false);
        settings.set_bool(lt::settings_pack::enable_upnp,false);settings.set_bool(lt::settings_pack::enable_natpmp,false);
// Swift exposes this explicit opt-in only to DEBUG QA fixtures.
        if(offlineVerification) {
            settings.set_bool(lt::settings_pack::enable_dht,false);
            settings.set_bool(lt::settings_pack::enable_incoming_tcp,false);settings.set_bool(lt::settings_pack::enable_outgoing_tcp,false);
            settings.set_bool(lt::settings_pack::enable_incoming_utp,false);settings.set_bool(lt::settings_pack::enable_outgoing_utp,false);
            settings.set_str(lt::settings_pack::listen_interfaces,"");settings.set_str(lt::settings_pack::dht_bootstrap_nodes,"");
        }
        if(localFixture) {
            settings.set_bool(lt::settings_pack::ssrf_mitigation,false);
            settings.set_bool(lt::settings_pack::enable_dht,false);
            settings.set_str(lt::settings_pack::listen_interfaces,"127.0.0.1:0");
            settings.set_str(lt::settings_pack::outgoing_interfaces,"127.0.0.1");
        }
        settings.set_int(lt::settings_pack::alert_mask,static_cast<int>(static_cast<std::uint32_t>(lt::alert_category::error | lt::alert_category::storage | lt::alert_category::status | lt::alert_category::tracker | lt::alert_category::dht)));
        lt::session_params params(settings);
        if(!localFixture) restrictDestinations(params.ip_filter);
        if(!localFixture && !offlineVerification) {
            try {
                auto cached=productionDhtCache().load(false);
                if(!cached.empty())params.dht_state=lt::read_session_params(lt::span<char const>(cached.data(),cached.size()),lt::session_handle::save_dht_state).dht_state;
            } catch(...) {} // Routing cache is optional; it must never block a transfer.
        }
        session=std::make_unique<lt::session>(std::move(params));
    }
    void alerts() {
        if(!session)return;
        std::vector<lt::alert*> alerts;session->pop_alerts(&alerts);
        for(auto* alert:alerts) {
            if(auto* checkedAlert=lt::alert_cast<lt::torrent_checked_alert>(alert)) {
                if(checkedAlert->handle==handle)checked=true;
            } else if(auto* saved=lt::alert_cast<lt::save_resume_data_alert>(alert)) {
                if(saved->handle!=handle)continue;
                if(!resume.empty())atomicWrite(resume,lt::write_resume_data_buf(saved->params));
                savePending=false;saveComplete=true;lastSave=std::chrono::steady_clock::now();
            } else if(auto* bad=lt::alert_cast<lt::save_resume_data_failed_alert>(alert)) {
                if(bad->handle==handle){savePending=false;failed=true;}
            } else if(auto* reply=lt::alert_cast<lt::tracker_reply_alert>(alert)) {
                if(reply->handle==handle)increment(discovery.tracker_replies);
            } else if(auto* bad=lt::alert_cast<lt::tracker_error_alert>(alert)) {
                if(bad->handle==handle)increment(discovery.tracker_failures);
            } else if(auto* bad=lt::alert_cast<lt::listen_failed_alert>(alert)) {
                increment(discovery.listen_failures);
                discovery.listen_failure_kind=bad->error==boost::system::errc::permission_denied ? 1 : bad->error==boost::system::errc::address_in_use ? 2 : 3;
            } else if(lt::alert_cast<lt::dht_error_alert>(alert)) {
                increment(discovery.dht_failures);
            } else if(auto* stats=lt::alert_cast<lt::dht_stats_alert>(alert)) {
                int nodes=0;
                for(auto const& bucket:stats->routing_table)nodes=std::min(1000000,nodes+std::min(1000000,std::max(0,bucket.num_nodes)));
                if(dhtNodeTables.size()<64 || dhtNodeTables.count(stats->nid.to_string()))dhtNodeTables[stats->nid.to_string()]=nodes;
                int total=0;for(auto const& table:dhtNodeTables)total=std::min(1000000,total+table.second);
                discovery.dht_nodes=total;
            } else if(lt::alert_cast<lt::torrent_error_alert>(alert) || lt::alert_cast<lt::file_error_alert>(alert)) failed=true;
        }
    }
    void pause() {
        if(!session)return;
        bool checkpointFailed=false;
        if(handle.is_valid()) {
            handle.pause();
            try {
                if(!resume.empty()) {
                    saveComplete=false;savePending=true;
                    handle.save_resume_data(lt::torrent_handle::flush_disk_cache|lt::torrent_handle::save_info_dict);
                    auto deadline=std::chrono::steady_clock::now()+std::chrono::seconds(6);
                    while(!saveComplete && std::chrono::steady_clock::now()<deadline) {alerts();if(!savePending)break;std::this_thread::sleep_for(std::chrono::milliseconds(20));}
                    checkpointFailed=!saveComplete;
                }
            } catch(...) {checkpointFailed=true;}
            session->remove_torrent(handle);
            session->get_torrents(); // Synchronous barrier after removal request.
        }
        if(!localFixture && !offlineVerification) {
            try {
                auto state=session->session_state(lt::session_handle::save_dht_state);
                if(!state.dht_state.nodes.empty() || !state.dht_state.nodes6.empty())
                    productionDhtCache().store(lt::write_session_params_buf(state,lt::session_handle::save_dht_state),false);
            } catch(...) {} // Best effort only; resume checkpoint errors retain their existing handling.
        }
        // Session shutdown joins disk/network work: no writes survive pause/cancel return.
        session.reset();handle={};info.reset();savePending=false;selected.clear();
        require(!checkpointFailed,-5,"Torrent paused but resume checkpoint could not be saved");
    }
};
namespace {
MBTorrentMetadata *metadata(MBTorrentEngine &engine,bool selectedOnly) {
    auto info=engine.handle.torrent_file();require(bool(info),-3,"Torrent metadata is unavailable");validate(*info);
    auto params=engine.handle.get_resume_data(lt::torrent_handle::save_info_dict);
    params.ti=std::make_shared<lt::torrent_info>(*info);
    // Retain both magnet trackers and discovered peers before the picker releases the session.
    std::vector<lt::peer_info> peers;engine.handle.get_peer_info(peers);
    for(auto const& peer:peers)if(params.peers.size()<128 && std::find(params.peers.begin(),params.peers.end(),peer.ip)==params.peers.end())params.peers.push_back(peer.ip);
    auto bytes=lt::write_torrent_file_buf(params,lt::write_flags::allow_missing_piece_layer);
    require(bytes.size()<=metadataLimit,-3,"Torrent metadata is too large");
    auto* out=static_cast<MBTorrentMetadata*>(std::calloc(1,sizeof(MBTorrentMetadata)));if(!out)throw std::bad_alloc();
    try {
        out->name=copy(info->name());out->info_hash=copy(hash(info->info_hashes()));
        out->torrent_size=bytes.size();out->torrent_data=static_cast<uint8_t*>(std::malloc(bytes.size()));if(!out->torrent_data)throw std::bad_alloc();std::memcpy(out->torrent_data,bytes.data(),bytes.size());
        auto const& files=info->files();out->files=static_cast<MBTorrentFile*>(std::calloc(size_t(files.num_files()),sizeof(MBTorrentFile)));if(!out->files)throw std::bad_alloc();
        for(auto index:files.file_range()) {
            if(files.pad_file_at(index) || (selectedOnly && !engine.selected.count(static_cast<int>(index))))continue;
            auto& file=out->files[out->file_count++];file.index=static_cast<int>(index);file.bytes=files.file_size(index);file.path=copy(files.file_path(index));
        }
        out->peer_hints=static_cast<char**>(std::calloc(params.peers.size(),sizeof(char*)));if(!params.peers.empty()&&!out->peer_hints)throw std::bad_alloc();
        for(auto const& peer:params.peers)out->peer_hints[out->peer_count++]=copy(endpoint(peer));
        if(!engine.resume.empty())atomicWrite(engine.resume,lt::write_resume_data_buf(params));
        return out;
    }catch(...){mb_torrent_metadata_free(out);throw;}
}
template<typename Function> int boundary(char* error,size_t capacity,Function function) noexcept {
    try {function();message(error,capacity,"");return 0;}catch(Failure const& failure){return fail(error,capacity,failure.code,failure.message);}catch(...){return fail(error,capacity,-1,"Native torrent operation failed");}
}
}
extern "C" MBTorrentEngine* mb_torrent_create(int32_t local,char* error,size_t capacity) {
    try {auto* engine=new MBTorrentEngine(local!=0);message(error,capacity,"");return engine;}catch(...){message(error,capacity,"Native torrent engine could not start");return nullptr;}
}
extern "C" MBTorrentEngine* mb_torrent_create_verifier(char* error,size_t capacity) {
    try {auto* engine=new MBTorrentEngine(false,true);message(error,capacity,"");return engine;}catch(...){message(error,capacity,"Local verification could not start");return nullptr;}
}
extern "C" void mb_torrent_destroy(MBTorrentEngine* engine) {try{if(engine){try{engine->pause();}catch(...){}delete engine;}}catch(...){} }
extern "C" void mb_torrent_metadata_free(MBTorrentMetadata* result) {
    if(!result)return;std::free(result->name);std::free(result->info_hash);std::free(result->torrent_data);
    for(size_t i=0;i<result->file_count;++i)std::free(result->files[i].path);std::free(result->files);
    for(size_t i=0;i<result->peer_count;++i)std::free(result->peer_hints[i]);std::free(result->peer_hints);std::free(result);
}
extern "C" int32_t mb_torrent_metadata_start(MBTorrentEngine* engine,const char* magnet,const char* directory,char* error,size_t capacity) {
    return boundary(error,capacity,[&]{require(engine&&magnet&&directory,-2,"Invalid torrent request");engine->pause();engine->resetDiscovery();engine->ensureSession();
        lt::error_code ec;auto params=lt::parse_magnet_uri(magnet,ec);require(!ec,-2,"Invalid magnet");engine->expectedHash=hash(params.info_hashes);
        fs::create_directories(directory);params.save_path=directory;
        // Set before add: metadata arrival cannot start payload requests.
        params.flags|=lt::torrent_flags::upload_mode|lt::torrent_flags::default_dont_download;
        params.flags&=~lt::torrent_flags::auto_managed;params.flags&=~lt::torrent_flags::paused;
        engine->metadataMode=true;engine->failed=false;engine->resume=fs::path(directory)/"metadata.resume";
        if(!engine->localFixture) restrictTorrent(params);
        engine->handle=engine->session->add_torrent(params,ec);require(!ec&&engine->handle.is_valid(),-1,"Magnet metadata lookup could not start");
    });
}
extern "C" int32_t mb_torrent_metadata_poll(MBTorrentEngine* engine,MBTorrentMetadata** result,char* error,size_t capacity) {
    int ready=0;int status=boundary(error,capacity,[&]{require(engine&&result,-3,"No metadata operation");*result=nullptr;engine->alerts();require(!engine->failed,-1,"Torrent metadata lookup failed");
        auto state=engine->handle.status();require(!state.errc,-1,"Torrent metadata lookup failed");if(!state.has_metadata || (!engine->metadataMode && !state.is_finished))return;
        auto info=engine->handle.torrent_file();require(info&&hash(info->info_hashes())==engine->expectedHash,-3,"Metadata identity does not match magnet");
        *result=metadata(*engine,!engine->metadataMode);ready=1;
    });return status<0?status:ready;
}
extern "C" int32_t mb_torrent_metadata_status(MBTorrentEngine* engine,MBTorrentDiscoveryStatus* result,char* error,size_t capacity) {
    return boundary(error,capacity,[&]{
        require(engine&&result,-3,"No metadata operation");engine->alerts();
        if(engine->session) {
            auto now=std::chrono::steady_clock::now();
            if(engine->lastDhtStats==std::chrono::steady_clock::time_point::min() || now-engine->lastDhtStats>=std::chrono::seconds(1)) {
                engine->session->post_dht_stats();engine->lastDhtStats=now;
            }
        }
        if(engine->handle.is_valid())engine->discovery.peers=std::max(0,engine->handle.status().num_peers);
        *result=engine->discovery;
    });
}
extern "C" int32_t mb_torrent_download_start(MBTorrentEngine* engine,const uint8_t* data,size_t length,const char* expected,const char* directory,const char* resumeFile,const char* magnet,const char*const* hints,size_t hintCount,const int32_t* selection,size_t count,char* error,size_t capacity) {
    return boundary(error,capacity,[&]{require(engine&&data&&length&&length<=metadataLimit&&expected&&directory&&resumeFile&&magnet&&selection&&count&&count<=10000&&hintCount<=128,-3,"Invalid selected torrent download");
        engine->pause();engine->ensureSession();lt::error_code ec;
        auto info=std::make_shared<lt::torrent_info>(reinterpret_cast<char const*>(data),int(length),ec);require(!ec,-3,"Invalid torrent metadata");validate(*info);
        require(hash(info->info_hashes())==expected,-3,"Torrent metadata identity mismatch");
        validateDestination(*info,directory);
        auto bootstrap=lt::parse_magnet_uri(magnet,ec);require(!ec&&hash(bootstrap.info_hashes)==expected,-2,"Magnet identity mismatch");
        engine->expectedHash=expected;
        auto bytes=read(resumeFile);lt::add_torrent_params params;
        if(!bytes.empty()){params=lt::read_resume_data(lt::span<char const>(bytes.data(),bytes.size()),ec);if(ec||!params.info_hashes.has_v1()||hash(params.info_hashes)!=expected)params=lt::add_torrent_params{};}
        // Local verification discards every resume have-bit and network locator.
        // File existence forces a fresh disk hash check, never a trusted fast-resume.
        if(engine->offlineVerification)params=lt::add_torrent_params{};
        params.ti=info;params.info_hashes=info->info_hashes();params.save_path=directory;params.renamed_files.clear();
        mergeSuppliedTrackers(params,bootstrap);
        for(auto const& peer:bootstrap.peers)if(params.peers.size()<128)params.peers.push_back(peer);
        for(size_t i=0;i<hintCount&&params.peers.size()<128;++i)if(auto peer=parseEndpoint(hints[i]))params.peers.push_back(*peer);
        if(engine->offlineVerification) {
            params.trackers.clear();params.tracker_tiers.clear();params.peers.clear();params.banned_peers.clear();params.url_seeds.clear();params.http_seeds.clear();
            params.flags|=lt::torrent_flags::deprecated_override_trackers|lt::torrent_flags::deprecated_override_web_seeds|lt::torrent_flags::disable_dht|lt::torrent_flags::disable_lsd|lt::torrent_flags::disable_pex;
            params.flags&=~lt::torrent_flags::seed_mode;
        }
        auto const& files=info->files();params.file_priorities.assign(size_t(files.num_files()),lt::dont_download);engine->selected.clear();
        for(size_t i=0;i<count;++i){require(selection[i]>=0&&selection[i]<files.num_files()&&!files.pad_file_at(lt::file_index_t(selection[i])),-3,"Invalid torrent file selection");engine->selected.insert(selection[i]);params.file_priorities[size_t(selection[i])]=lt::default_priority;}
        require(engine->selected.size()==count,-3,"Duplicate torrent file selection");
        fs::create_directories(directory);params.flags&=~lt::torrent_flags::auto_managed;params.flags&=~lt::torrent_flags::upload_mode;params.flags&=~lt::torrent_flags::default_dont_download;params.flags|=lt::torrent_flags::paused;
        if(!engine->localFixture) restrictTorrent(params);
        engine->handle=engine->session->add_torrent(params,ec);require(!ec&&engine->handle.is_valid(),-1,"Selected torrent could not start");
        engine->resume=engine->offlineVerification?fs::path{}:fs::path(resumeFile);engine->info=info;engine->metadataMode=false;engine->failed=false;engine->lastSave=std::chrono::steady_clock::now();
        // Existing lengths or resume have-pieces bits are never a substitute for piece verification.
        engine->checked=false;engine->handle.force_recheck();engine->handle.resume();
    });
}
extern "C" int32_t mb_torrent_poll(MBTorrentEngine* engine,MBTorrentProgress* out,char* error,size_t capacity) {
    int complete=0;int status=boundary(error,capacity,[&]{require(engine&&out&&!engine->metadataMode&&engine->info,-3,"No selected torrent operation");engine->alerts();require(!engine->failed,-1,"Torrent storage or transfer failed");
        auto state=engine->handle.status();require(!state.errc,-1,"Torrent transfer failed");auto progress=engine->handle.file_progress(lt::torrent_handle::piece_granularity);
        *out={};auto const& files=engine->info->files();bool selectedComplete=true;
        for(auto index:files.file_range()){if(files.pad_file_at(index))continue;out->total_bytes+=files.file_size(index);if(engine->selected.count(static_cast<int>(index))){out->selected_bytes+=files.file_size(index);auto done=size_t(static_cast<int>(index))<progress.size()?progress[size_t(static_cast<int>(index))]:0;out->selected_completed_bytes+=std::min(done,files.file_size(index));if(done!=files.file_size(index))selectedComplete=false;}}
        // Persistent payload totals survive a checkpoint; the session counter resets on pause.
        out->downloaded_bytes=std::max(int64_t(0),state.all_time_download);
        // status() includes query_accurate_download_counters: completed/writing
        // blocks in unfinished wanted pieces count here, unlike verified file_progress.
        out->wanted_total_bytes=std::max(int64_t(0),state.total_wanted);
        out->wanted_done_bytes=std::clamp(state.total_wanted_done,int64_t(0),out->wanted_total_bytes);
        out->checking_saved_pieces=!engine->checked || state.state==lt::torrent_status::checking_files || state.state==lt::torrent_status::checking_resume_data;
        out->verified_complete=engine->checked&&state.is_finished&&selectedComplete&&state.state!=lt::torrent_status::checking_files&&state.state!=lt::torrent_status::checking_resume_data;
        if(engine->offlineVerification && !out->checking_saved_pieces && !out->verified_complete)throw Failure{-3,"Saved pieces are incomplete or damaged"};
        complete=out->verified_complete?1:0;
        if(!engine->savePending&&std::chrono::steady_clock::now()-engine->lastSave>std::chrono::seconds(30)){engine->savePending=true;engine->handle.save_resume_data(lt::torrent_handle::flush_disk_cache|lt::torrent_handle::save_info_dict);}
    });return status<0?status:complete;
}
extern "C" int32_t mb_torrent_pause(MBTorrentEngine* engine,char* error,size_t capacity) {
    return boundary(error,capacity,[&]{require(engine,-1,"Torrent engine unavailable");engine->pause();});
}

extern "C" int32_t mb_torrent_destination_allowed_for_test(char const* address) {
    try {
        if(!address)return -1;
        lt::ip_filter filter;
        restrictDestinations(filter);
        return filter.access(lt::make_address(address)) == 0 ? 1 : 0;
    }catch(...){return -1;}
}
extern "C" int32_t mb_torrent_tracker_tiers_for_test(int32_t* output,size_t capacity) {
    try {
        if(!output || capacity<4)return -1;
        lt::add_torrent_params params;params.trackers={"https://tracker.example/a","https://tracker.example/extra","https://tracker.example/a"};params.tracker_tiers={0};
        lt::error_code ec;auto supplied=lt::parse_magnet_uri("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&tr=https%3A%2F%2Ftracker.example%2Fa&tr=https%3A%2F%2Ftracker.example%2Fb&tr=https%3A%2F%2Ftracker.example%2Fb&tr=https%3A%2F%2Ftracker.example%2Fc",ec);
        if(ec)return -1;mergeSuppliedTrackers(params,supplied);
        std::vector<std::string> expected={"https://tracker.example/a","https://tracker.example/b","https://tracker.example/c","https://tracker.example/extra"};
        if(params.trackers!=expected || params.tracker_tiers.size()!=expected.size())return -1;
        for(size_t i=0;i<4;++i)output[i]=params.tracker_tiers[i];return 4;
    }catch(...){return -1;}
}
extern "C" int32_t mb_torrent_dht_cache_contract_for_test(void) {
    try {
        // Local value exercises the production cache implementation without mutating
        // the running app's routing cache or constructing a network session.
        DhtStateCache cache;lt::session_params params;lt::error_code ec;
        auto address=lt::make_address("192.0.2.1",ec);if(ec)return -1;
        params.dht_state.nodes.emplace_back(address,6881);params.ext_state["excluded-setting"]="not-routing-data";
        auto data=lt::write_session_params_buf(params,lt::session_handle::save_dht_state);int result=0;
        if(cache.store(data,false) && cache.load(false)==data)result|=1;
        if(!cache.store(std::vector<char>{'x'},true) && cache.load(true).empty() && cache.load(false)==data)result|=2;
        if(!cache.store(std::vector<char>(DhtStateCache::limit+1,'x'),false) && cache.load(false)==data)result|=4;
        auto restored=lt::read_session_params(lt::span<char const>(data.data(),data.size()),lt::session_handle::save_dht_state);
        if(restored.dht_state.nodes.size()==1 && restored.ext_state.empty())result|=8;
        if(cache.store(std::vector<char>(DhtStateCache::limit,'x'),false) && cache.load(false).size()==DhtStateCache::limit)result|=16;
        return result;
    }catch(...){return -1;}
}
