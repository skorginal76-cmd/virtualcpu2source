// Host JVM checks for VirtualConfigParser, VirtualConfigRegistry and VfsCpuInterceptor.
// Run after compiling the app classes (kotlinc -jvm-target 1.8 ... -d classes):
//   kotlinc -no-stdlib -no-reflect -cp classes:kotlin-stdlib.jar:android.jar -d out ParserVfsHarness.kt
//   java -cp out:classes:kotlin-stdlib.jar:android.jar ParserVfsHarnessKt
import com.vcpu2.subsystem.*
import java.io.FileNotFoundException

var failures = 0
fun check(name: String, ok: Boolean) { println((if (ok) "PASS " else "FAIL ") + name); if (!ok) failures++ }
inline fun <reified T : Throwable> throws(name: String, block: () -> Unit) {
    val ok = try { block(); false } catch (t: Throwable) { t is T }
    check(name, ok)
}

fun main() {
    val topo = "SYS_ARCH=ARM64-V9.5-A;CLUSTERS=2;C0_TYPE=Oryon-Ultra-v4:COUNT=2:FREQ=5200000:AFFINITY=0-1:POLICY=SCHED_DEADLINE;C1_TYPE=Oryon-Phoenix-v4:COUNT=6:FREQ=4200000:AFFINITY=2-7:POLICY=SCHED_NORMAL"
    val cache = "L1d=192KB:L1i=192KB:L2_C0=24MB:L2_C1=16MB:L3_SLC=48MB;NPU_FLOPS=90TFLOPS;VIRTUAL_GPU=Adreno-860;GPU_FREQ=6800MHz"
    val cfg = VirtualConfigParser.parse(topo, cache)
    check("service defaults equal the profile under test", AdvancedVirtualCpuService.DEFAULT_TOPOLOGY == topo && AdvancedVirtualCpuService.DEFAULT_CACHE == cache)
    check("8 cores / 2 clusters / v9.5", cfg.topology.totalCores == 8 && cfg.topology.clusters.size == 2 && cfg.topology.arch == "ARM64-V9.5-A")
    check("cluster0 ultra rt @ 5.2 GHz", cfg.topology.clusters[0].isRealtime && cfg.topology.clusters[0].freqKhz == 5200000L && cfg.topology.clusters[0].lastCpu == 1)
    check("cluster1 phoenix normal @ 4.2 GHz", !cfg.topology.clusters[1].isRealtime && cfg.topology.clusters[1].count == 6 && cfg.topology.clusters[1].freqKhz == 4200000L)
    check("cache sizes", cfg.cache.l1dBytes == 196608L && cfg.cache.l1iBytes == 196608L && cfg.cache.l2BytesByCluster[0] == (24L shl 20) && cfg.cache.l2BytesByCluster[1] == (16L shl 20) && cfg.cache.l3Bytes == (48L shl 20))
    check("npu 90 TFLOPS + gpu name", cfg.cache.npuFlops == 90e12 && cfg.cache.virtualGpu == "Adreno-860")
    check("gpu clock is 6800 MHz", cfg.cache.gpuFreqHz == 6_800_000_000L)
    check("props overlay", cfg.properties["ro.soc.model"] == "SM8950" && cfg.properties["ro.product.cpu.abilist"] == "arm64-v8a,arm64-v9a")
    check("gpu frequency units", VirtualConfigParser.parse(topo, cache.replace("6800MHz", "6GHz")).cache.gpuFreqHz == 6_000_000_000L &&
        VirtualConfigParser.parse(topo, cache.replace("6800MHz", "6800000KHZ")).cache.gpuFreqHz == 6_800_000_000L)

    // registry inactive: falls through to the real file
    check("inactive: not virtual", !VfsCpuInterceptor.isVirtualPath("/proc/cpuinfo") && !VfsCpuInterceptor.isVirtualPath("/sys/class/kgsl/kgsl-3d0/max_gpuclk") && VfsCpuInterceptor.render("/proc/cpuinfo") == null)
    check("inactive: real read works", VfsCpuInterceptor.readText("/proc/version").isNotEmpty())

    check("install once", VirtualConfigRegistry.install(cfg) && !VirtualConfigRegistry.install(cfg))
    val info = VfsCpuInterceptor.readText("/proc/cpuinfo")
    check("cpuinfo 8 processors", info.lines().count { it.startsWith("processor") } == 8)
    check("cpuinfo hardware line", info.contains("Hardware\t: Qualcomm Technologies, Inc SM8950"))
    check("cpuinfo parts differ per cluster", info.contains("CPU part\t: 0x010") && info.contains("CPU part\t: 0x011"))
    check("present = 0-7", VfsCpuInterceptor.readText("/sys/devices/system/cpu/present") == "0-7\n")
    check("online/possible", VfsCpuInterceptor.readText("/sys/devices/system/cpu/online") == "0-7\n" && VfsCpuInterceptor.readText("/sys/devices/system/cpu/possible") == "0-7\n")
    check("cpu0 max freq", VfsCpuInterceptor.readText("/sys/devices/system/cpu/cpu0/cpufreq/scaling_max_freq") == "5200000\n")
    check("cpu7 max freq", VfsCpuInterceptor.readText("/sys/devices/system/cpu/cpu7/cpufreq/scaling_max_freq") == "4200000\n")
    val cur = VfsCpuInterceptor.readText("/sys/devices/system/cpu/cpu3/cpufreq/scaling_cur_freq").trim().toLong()
    check("cur freq within 55..100%", cur in (4200000L * 55 / 100)..4200000L)
    check("governor", VfsCpuInterceptor.readText("/sys/devices/system/cpu/cpu0/cpufreq/scaling_governor") == "walt\n")
    check("path normalisation", VfsCpuInterceptor.readText("/proc/../proc//cpuinfo") == info)
    check("readLines", VfsCpuInterceptor.readLines("/sys/devices/system/cpu/present") == listOf("0-7"))
    throws<FileNotFoundException>("cpu8 does not exist") { VfsCpuInterceptor.readText("/sys/devices/system/cpu/cpu8/cpufreq/scaling_max_freq") }

    fun gpu(file: String) = VfsCpuInterceptor.readText("/sys/class/kgsl/kgsl-3d0/$file")
    check("gpu_model", gpu("gpu_model") == "Adreno-860\n")
    check("max_gpuclk is 6.8 GHz in Hz", gpu("max_gpuclk") == "6800000000\n")
    check("max / min clock mhz", gpu("max_clock_mhz") == "6800\n" && gpu("min_clock_mhz") == "850\n")
    check("devfreq max / min", gpu("devfreq/max_freq") == "6800000000\n" && gpu("devfreq/min_freq") == "850000000\n")
    check("devfreq governor", gpu("devfreq/governor") == "msm-adreno-tz\n")
    check("devfreq steps ascend to max", gpu("devfreq/available_frequencies") == "850000000 1700000000 3400000000 5100000000 6800000000\n")
    val gcur = gpu("gpuclk").trim().toLong()
    check("gpuclk within 20..100% on a MHz boundary", gcur in 1_360_000_000L..6_800_000_000L && gcur % 1_000_000L == 0L && gpu("devfreq/cur_freq").trim().toLong() in 1_360_000_000L..6_800_000_000L)
    check("gpu busy percentage format", Regex("""\d+ %\n""").matches(gpu("gpu_busy_percentage")))
    check("other kgsl files untouched", !VfsCpuInterceptor.isVirtualPath("/sys/class/kgsl/kgsl-3d0/other"))

    check("non-virtual path untouched", VfsCpuInterceptor.readText("/proc/version") == java.io.File("/proc/version").readText())
    check("other cpu files untouched", !VfsCpuInterceptor.isVirtualPath("/sys/devices/system/cpu/cpu0/online"))
    check("system props via overlay", VirtualSystemProperties.get("ro.soc.model") == "SM8950" && VirtualSystemProperties.get("ro.nope", "x") == "x")
    VirtualConfigRegistry.clear()
    check("cleared: real again", VirtualSystemProperties.get("ro.soc.model") == null && !VfsCpuInterceptor.isVirtualPath("/proc/cpuinfo"))

    val c0 = "C0_TYPE=A:COUNT=2:FREQ=1000:AFFINITY=0-1:POLICY=SCHED_NORMAL"
    val gpuTail = ";GPU_FREQ=1MHz"
    fun bad(t: String, c: String = cache) { VirtualConfigParser.parse(t, c) }
    throws<ConfigParseException>("reject: empty") { bad("") }
    throws<ConfigParseException>("reject: unknown key") { bad("SYS_ARCH=ARM64-V9-A;CLUSTERS=1;$c0;FOO=1") }
    throws<ConfigParseException>("reject: cluster count mismatch") { bad("SYS_ARCH=ARM64-V9-A;CLUSTERS=2;$c0") }
    throws<ConfigParseException>("reject: COUNT vs AFFINITY") { bad("SYS_ARCH=ARM64-V9-A;CLUSTERS=1;C0_TYPE=A:COUNT=3:FREQ=1000:AFFINITY=0-1:POLICY=SCHED_NORMAL") }
    throws<ConfigParseException>("reject: bad policy") { bad("SYS_ARCH=ARM64-V9-A;CLUSTERS=1;C0_TYPE=A:COUNT=2:FREQ=1000:AFFINITY=0-1:POLICY=SCHED_MAGIC") }
    throws<ConfigParseException>("reject: gap in cpu numbering") { bad("SYS_ARCH=ARM64-V9-A;CLUSTERS=2;$c0;C1_TYPE=B:COUNT=1:FREQ=1000:AFFINITY=3-3:POLICY=SCHED_NORMAL") }
    throws<ConfigParseException>("reject: bad arch") { bad("SYS_ARCH=X86;CLUSTERS=1;$c0") }
    throws<ConfigParseException>("reject: duplicate cluster") { bad("SYS_ARCH=ARM64-V9-A;CLUSTERS=2;$c0;$c0") }
    val oneCluster = "SYS_ARCH=ARM64-V9-A;CLUSTERS=1;$c0"
    throws<ConfigParseException>("reject: missing L2") { bad(oneCluster, "L1d=1KB:L1i=1KB:L3_SLC=1MB;NPU_FLOPS=1GFLOPS;VIRTUAL_GPU=x$gpuTail") }
    throws<ConfigParseException>("reject: bad size unit") { bad(oneCluster, "L1d=1XB:L1i=1KB:L2_C0=1MB:L3_SLC=1MB;NPU_FLOPS=1GFLOPS;VIRTUAL_GPU=x$gpuTail") }
    throws<ConfigParseException>("reject: L2 for unknown cluster") { bad(oneCluster, "L1d=1KB:L1i=1KB:L2_C0=1MB:L2_C5=1MB:L3_SLC=1MB;NPU_FLOPS=1GFLOPS;VIRTUAL_GPU=x$gpuTail") }
    val goodCache = "L1d=1KB:L1i=1KB:L2_C0=1MB:L3_SLC=1MB;NPU_FLOPS=1GFLOPS;VIRTUAL_GPU=x"
    check("minimal cache parses", VirtualConfigParser.parse(oneCluster, goodCache + gpuTail).cache.gpuFreqHz == 1_000_000L)
    throws<ConfigParseException>("reject: missing GPU_FREQ") { bad(oneCluster, goodCache) }
    throws<ConfigParseException>("reject: bad GPU_FREQ unit") { bad(oneCluster, goodCache + ";GPU_FREQ=5XHz") }
    throws<ConfigParseException>("reject: GPU_FREQ zero") { bad(oneCluster, goodCache + ";GPU_FREQ=0MHz") }
    throws<ConfigParseException>("reject: GPU_FREQ absurd") { bad(oneCluster, goodCache + ";GPU_FREQ=9999999GHz") }
    println(if (failures == 0) "ALL KOTLIN HOST TESTS PASSED" else "$failures FAILURE(S)")
    if (failures != 0) System.exit(1)
}
