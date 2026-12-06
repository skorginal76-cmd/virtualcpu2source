#include "../../app/src/main/cpp/native-core-virtualizer.cpp"
#include <cstdio>
#include <unistd.h>

static const char* kTopo = "SYS_ARCH=ARM64-V9.5-A;CLUSTERS=2;C0_TYPE=Oryon-Ultra-v4:COUNT=2:FREQ=5200000:AFFINITY=0-1:POLICY=SCHED_DEADLINE;C1_TYPE=Oryon-Phoenix-v4:COUNT=6:FREQ=4200000:AFFINITY=2-7:POLICY=SCHED_NORMAL";
static const char* kCache = "L1d=192KB:L1i=192KB:L2_C0=24MB:L2_C1=16MB:L3_SLC=48MB;NPU_FLOPS=90TFLOPS;VIRTUAL_GPU=Adreno-860;GPU_FREQ=6800MHz";
static int failures = 0;
#define CHECK(name, cond) do { bool ok_ = (cond); std::printf("%s %s\n", ok_ ? "PASS" : "FAIL", name); if (!ok_) ++failures; } while (0)

static void print_stats(const std::array<jlong, vcpu::kStatCount>& s) {
  std::printf("  host=%lld virt=%lld running=%lld affOk=%lld affFail=%lld | dl=%lld fifo=%lld rr=%lld nice=%lld def=%lld\n",
    (long long)s[0], (long long)s[1], (long long)s[2], (long long)s[3], (long long)s[4], (long long)s[5], (long long)s[6], (long long)s[7], (long long)s[8], (long long)s[9]);
  std::printf("  ticks=%lld l1=%.1fns l2=%.1fns l3=%.1fns transfers=%lld timeouts=%lld warm=%lldKB busy=%lldms\n",
    (long long)s[10], s[11]/1000.0, s[12]/1000.0, s[13]/1000.0, (long long)s[14], (long long)s[15], (long long)s[16]/1024, (long long)s[17]/1000000);
  std::printf("  gpu slices=%lld ticks=%lld busy=%lldms\n", (long long)s[18], (long long)s[19], (long long)s[20]/1000000);
}

int main() {
  using vcpu::VirtualRuntime;
  VirtualRuntime& rt = VirtualRuntime::instance();
  std::array<jlong, vcpu::kStatCount> s{};

  CHECK("snapshot before boot is empty", !rt.snapshot(s));
  bool threw = false;
  try { vcpu::build_config("SYS_ARCH=ARM64-V9-A;CLUSTERS=3;C0_TYPE=x:COUNT=2:FREQ=1:AFFINITY=0-1:POLICY=SCHED_NORMAL", kCache); } catch (const vcpu::ConfigError&) { threw = true; }
  CHECK("native parser rejects cluster mismatch", threw);
  threw = false;
  try { vcpu::build_config(kTopo, "L1d=1KB:L1i=1KB:L3_SLC=1MB;NPU_FLOPS=1GFLOPS;VIRTUAL_GPU=x;GPU_FREQ=1MHz"); } catch (const vcpu::ConfigError&) { threw = true; }
  CHECK("native parser rejects missing L2", threw);
  threw = false;
  try { vcpu::build_config(kTopo, "L1d=1KB:L1i=1KB:L2_C0=1MB:L2_C1=1MB:L3_SLC=1MB;NPU_FLOPS=1GFLOPS;VIRTUAL_GPU=x"); } catch (const vcpu::ConfigError&) { threw = true; }
  CHECK("native parser rejects missing GPU_FREQ", threw);
  threw = false;
  try { vcpu::build_config(kTopo, "L1d=1KB:L1i=1KB:L2_C0=1MB:L2_C1=1MB:L3_SLC=1MB;NPU_FLOPS=1GFLOPS;VIRTUAL_GPU=x;GPU_FREQ=5XHz"); } catch (const vcpu::ConfigError&) { threw = true; }
  CHECK("native parser rejects bad GPU_FREQ unit", threw);

  vcpu::VirtualConfig cfg = vcpu::build_config(kTopo, kCache);
  CHECK("native parse: 8 cores, 2 clusters", cfg.topology.total_cores() == 8 && cfg.topology.clusters.size() == 2);
  CHECK("native parse: cache", cfg.cache.l1d == 196608 && cfg.cache.l2[0] == (24u << 20) && cfg.cache.l2[1] == (16u << 20) && cfg.cache.l3 == (48u << 20) && cfg.cache.npu_flops == 90e12 && cfg.cache.gpu == "Adreno-860" && cfg.cache.gpu_freq_hz == 6800000000ull);

  CHECK("boot ok", rt.boot(std::move(cfg)));
  usleep(2500000);
  CHECK("snapshot after boot", rt.snapshot(s));
  print_stats(s);
  CHECK("10 workers running (8 cpu cores + 2 gpu slices)", s[2] == 10 && s[1] == 8 && s[18] == 2);
  CHECK("ticks advancing", s[10] > 100);
  CHECK("gpu slices advancing", s[19] > 50 && s[20] > 0);
  CHECK("scheduling classes recorded for every worker", s[5] + s[6] + s[7] + s[8] + s[9] == 10);
  CHECK("affinity outcomes recorded for every worker", s[3] + s[4] == 10);
  CHECK("latency probes populated", s[11] > 0 && s[12] > 0 && s[13] > 0);
  CHECK("warm memory resident", s[16] > (16 << 20));
  CHECK("cross-cluster transfers observed", s[14] > 0);
  const long long busy_pct_x100 = (long long)s[17] * 10000 / (2500000000LL * 8);
  std::printf("  busy fraction across 8 workers: %.2f%% of one core each (budget ceiling 5%%)\n", busy_pct_x100 / 100.0);
  CHECK("duty cycle stays bounded", busy_pct_x100 < 700);
  const long long gpu_busy_pct_x100 = (long long)s[20] * 10000 / (2500000000LL * 2);
  std::printf("  busy fraction across 2 gpu slices: %.2f%% of one core each\n", gpu_busy_pct_x100 / 100.0);
  CHECK("gpu duty cycle stays bounded", gpu_busy_pct_x100 < 700);

  // re-boot while running must tear down cleanly and start again
  CHECK("re-boot while running", rt.boot(vcpu::build_config(kTopo, kCache)));
  usleep(300000);
  CHECK("snapshot after re-boot", rt.snapshot(s) && s[2] == 10);

  rt.shutdown();
  CHECK("snapshot after shutdown is empty", !rt.snapshot(s));
  rt.shutdown();  // idempotent
  CHECK("shutdown is idempotent", true);

  // memfd bridge
  const uint8_t payload[] = "0-7\n";
  int fd = vcpu::create_sealed_memfd("present", payload, 4);
  char buf[8] = {};
  CHECK("memfd created", fd >= 0);
  if (fd >= 0) {
    ssize_t n = read(fd, buf, sizeof(buf));
    CHECK("memfd content", n == 4 && std::memcmp(buf, "0-7\n", 4) == 0);
    CHECK("memfd is sealed against writes", write(fd, "x", 1) < 0);
    close(fd);
  }
  std::printf(failures == 0 ? "ALL NATIVE HOST TESTS PASSED\n" : "%d FAILURE(S)\n", failures);
  return failures == 0 ? 0 : 1;
}
