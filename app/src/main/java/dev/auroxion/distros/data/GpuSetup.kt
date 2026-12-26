package dev.auroxion.distros.data

/**
 * Giving a container a GPU driver that matches the phone it is running on.
 *
 * Everything here is read from the device and from the container, never assumed:
 * the GPU family and kernel driver from sysfs, the distro and libc from the
 * container's own /etc/os-release and loader, and what it already has from the
 * files that would make a driver work. A container that already has a driver is
 * left alone.
 *
 * The one package this app knows how to install is the PanVK build for Mali on
 * Alpine: lfdevs' mesa-for-android-container payload, which is a plain filesystem
 * tarball (libvulkan_panfrost.so, panfrost_icd.aarch64.json, two drirc files), not
 * an apk set. It is downloaded inside the container with its own wget, checked
 * against a pinned sha256 before anything is unpacked, and unpacked into /.
 */
data class DeviceGpu(
    val family: String,
    val model: String,
    val nodes: List<String>,
    val kernelDriver: String,
    val renderNodes: Int,
    val dmaHeaps: Int,
) {
    val line: String
        get() = buildString {
            append(family.ifBlank { "unknown GPU" })
            if (model.isNotBlank() && !model.equals(family, true)) append(" ($model)")
            if (kernelDriver.isNotBlank()) append(", kernel driver $kernelDriver")
            append(", ${nodes.size} device node${if (nodes.size == 1) "" else "s"}")
            append(", $renderNodes render node${if (renderNodes == 1) "" else "s"}")
            if (dmaHeaps > 0) append(", $dmaHeaps dma_heap${if (dmaHeaps == 1) "" else "s"}")
        }
}

data class ContainerGpu(
    val distro: String,
    val version: String,
    val libc: String,
    val vulkanLoader: Boolean,
    val payload: Boolean,
    val icd: Boolean,
) {
    val line: String
        get() = buildString {
            append(distro.ifBlank { "unknown distro" })
            if (version.isNotBlank()) append(" $version")
            if (libc.isNotBlank()) append(" ($libc)")
            append(if (payload && icd) ", PanVK already installed" else ", no PanVK payload")
            append(if (vulkanLoader) ", vulkan loader present" else ", no vulkan loader")
        }
}

data class GpuPlan(
    val install: Boolean,
    val detected: String,
    val action: String,
    val url: String? = null,
    val sha256: String? = null,
    /** What a launch exports once the payload is in place. */
    val env: Map<String, String> = emptyMap(),
)

object GpuSetup {
    private const val PANVK_URL =
        "https://github.com/lfdevs/mesa-for-android-container/releases/download/" +
            "panvk-27.0.0-devel-20261025-r1/panvk_27.0.0-devel-20261025-r1_alpine_3.24_arm64.tar.gz"
    private const val PANVK_SHA = "f932ceb68b6eceeb54e8a48e03144a6042f6e38008c4be841ae37cd11c591039"
    private const val ICD = "/usr/share/vulkan/icd.d/panfrost_icd.aarch64.json"

    suspend fun device(): DeviceGpu {
        val nodes = Shell.su("ls /dev 2>/dev/null | grep -E '^(mali[0-9]*|kgsl-3d0|pvrsrvkm)\$'")
            .output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        // gpuinfo is the kernel driver's own description of the part: "Mali-G57 r0p1 1x1".
        val info = Shell.su(
            "cat /sys/class/misc/mali0/device/gpuinfo 2>/dev/null; " +
                "cat /sys/module/mali_kbase/version 2>/dev/null; " +
                "cat /sys/class/kgsl/kgsl-3d0/gpu_model 2>/dev/null",
        ).output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val model = info.firstOrNull { it.contains("Mali", true) || it.contains("Adreno", true) }
            ?.substringBefore(" ") ?: ""
        val driver = info.firstOrNull { it.matches(Regex("[0-9]+\\.[0-9]+.*")) } ?: ""
        val family = when {
            nodes.any { it.startsWith("mali") } || info.any { it.contains("Mali", true) } -> "Mali"
            nodes.any { it.startsWith("kgsl") } || info.any { it.contains("Adreno", true) } -> "Adreno"
            nodes.any { it.startsWith("pvrsrvkm") } -> "PowerVR"
            else -> ""
        }
        val render = Shell.su("ls /dev/dri 2>/dev/null | grep -c '^renderD'").output.trim().toIntOrNull() ?: 0
        val heaps = Shell.su("ls /dev/dma_heap 2>/dev/null | wc -l").output.trim().toIntOrNull() ?: 0
        return DeviceGpu(family, model, nodes, driver, render, heaps)
    }

    suspend fun container(name: String): ContainerGpu {
        val script = """
osr=${'$'}(cat /etc/os-release 2>/dev/null)
id=${'$'}(printf '%s\n' "${'$'}osr" | sed -n "s/^ID=//p" | tr -d '"')
ver=${'$'}(printf '%s\n' "${'$'}osr" | sed -n "s/^VERSION_ID=//p" | tr -d '"')
libc=glibc
[ -e /lib/ld-musl-aarch64.so.1 ] && libc=musl
vk=no; ls /usr/lib/libvulkan.so* >/dev/null 2>&1 && vk=yes
pl=no; [ -f /usr/lib/libvulkan_panfrost.so ] && pl=yes
icd=no; [ -f $ICD ] && icd=yes
printf 'DISTRO=%s\nVER=%s\nLIBC=%s\nVK=%s\nPAYLOAD=%s\nICD=%s\n' "${'$'}id" "${'$'}ver" "${'$'}libc" "${'$'}vk" "${'$'}pl" "${'$'}icd"
"""
        val encoded = java.util.Base64.getEncoder().encodeToString(script.toByteArray())
        val out = Shell.su(
            "${Ds.BIN} --name='$name' run 'echo $encoded | base64 -d | sh'",
            30_000,
        ).output
        fun field(key: String) = out.lines().firstOrNull { it.startsWith("$key=") }
            ?.substringAfter("=")?.trim().orEmpty()
        return ContainerGpu(
            distro = field("DISTRO"),
            version = field("VER"),
            libc = field("LIBC"),
            vulkanLoader = field("VK") == "yes",
            payload = field("PAYLOAD") == "yes",
            icd = field("ICD") == "yes",
        )
    }

    /** What to do about it, from the two readings only. */
    fun plan(device: DeviceGpu, container: ContainerGpu): GpuPlan {
        val detected = "${device.line}; container: ${container.line}"
        val env = mapOf("VK_ICD_FILENAMES" to ICD)
        return when {
            container.payload && container.icd -> GpuPlan(
                install = false,
                detected = detected,
                action = "The container already has the PanVK driver; nothing to install, and a launch points Vulkan at it.",
                env = env,
            )
            // Built against Alpine 3.24's musl; 3.25 keeps the same musl ABI, so it is
            // offered there too, and the line says which release the build names.
            device.family == "Mali" && container.distro == "alpine" &&
                container.version.startsWith("3.2") && container.libc == "musl" -> GpuPlan(
                install = true,
                detected = detected,
                action = "Mali on Alpine ${container.version} (musl): install the PanVK build for this GPU " +
                    "(the package names Alpine 3.24; 3.25 uses the same musl ABI), checked against its sha256 before unpacking.",
                url = PANVK_URL,
                sha256 = PANVK_SHA,
                env = env,
            )
            device.family.isBlank() -> GpuPlan(
                install = false,
                detected = detected,
                action = "No GPU device node or driver description was readable, so no driver is chosen. Nothing is installed.",
            )
            else -> GpuPlan(
                install = false,
                detected = detected,
                action = "No package is known for ${device.family} on ${container.distro.ifBlank { "this distro" }}" +
                    " ${container.version} (${container.libc}). Nothing is installed rather than guessing at one.",
            )
        }
    }

    /**
     * Installs the payload inside the container. The download happens there, with the
     * container's own wget, and the sha256 is checked before the tarball is unpacked:
     * a wrong or truncated file stops before it can touch /.
     */
    /**
     * Installs the payload inside the container.
     *
     * Two sources, in this order: the container fetches it with its own wget/curl,
     * and if that cannot happen the app pushes the copy it carries in its own assets
     * through the container's shell. Either way the sha256 is checked before anything
     * is unpacked, and the journal says which source was used.
     */
    suspend fun install(name: String, plan: GpuPlan, context: android.content.Context? = null): String? {
        val url = plan.url ?: return "No package is chosen for this container"
        val sha = plan.sha256 ?: "No checksum is known for that package"
        if (sha.length != 64) return "No checksum is known for that package"

        val fetch = Shell.su(
            "${Ds.BIN} --name='$name' run 'cd /tmp; rm -f /tmp/panvk.tar.gz; " +
                "if command -v wget >/dev/null 2>&1; then wget -q -O /tmp/panvk.tar.gz \"$url\"; " +
                "elif command -v curl >/dev/null 2>&1; then curl -fsSL -o /tmp/panvk.tar.gz \"$url\"; " +
                "else echo __NODOWNLOADER__; exit 3; fi; " +
                "if [ -s /tmp/panvk.tar.gz ]; then echo __GOT__; else echo __NOFILE__; fi'",
            180_000,
        ).output

        var source = "the container fetched it"
        if (!fetch.contains("__GOT__")) {
            // The bundled copy. It goes in through the container's shell, in chunks, as
            // base64: there is no shared path between the app and a running container
            // that this app may write to.
            val pushed = pushBundled(name, context)
            if (pushed != null) {
                Journal.record("GPU driver: bundled payload could not be pushed for '$name'", 1, pushed)
                return pushed
            }
            source = "the app's own bundled copy"
        }

        val unpack = Shell.su(
            "${Ds.BIN} --name='$name' run 'got=\$(sha256sum /tmp/panvk.tar.gz 2>/dev/null | cut -d\" \" -f1); " +
                "if [ \"\$got\" != \"$sha\" ]; then echo \"__SHA__ \$got\"; rm -f /tmp/panvk.tar.gz; exit 4; fi; " +
                "tar -xzf /tmp/panvk.tar.gz -C / && rm -f /tmp/panvk.tar.gz /tmp/panvk.b64 && " +
                "if [ -f /usr/lib/libvulkan_panfrost.so ] && [ -f $ICD ]; then echo __OK__; else echo __MISSING__; fi'",
            180_000,
        ).output
        val error = when {
            unpack.contains("__OK__") -> null
            unpack.contains("__SHA__") ->
                "The payload did not match the pinned sha256 (got ${unpack.substringAfter("__SHA__").trim().take(64)}), so nothing was unpacked."
            unpack.contains("__MISSING__") ->
                "The tarball was unpacked but the driver files are not where they should be; nothing is claimed."
            else -> "The install did not finish: ${unpack.trim().take(200)}"
        }
        Journal.record(
            "GPU driver install for '$name'",
            if (error == null) 0 else 1,
            if (error == null) "PanVK unpacked into / from $source and both files are in place" else error,
        )
        return error
    }

    /**
     * Copies the payload the app carries into the container, in base64 chunks, and
     * leaves it at /tmp/panvk.b64. Returns null when it landed, or why it did not.
     */
    private suspend fun pushBundled(name: String, context: android.content.Context?): String? {
        if (context == null) return "There is no bundled copy to fall back to, and the container could not download it."
        val bytes = runCatching {
            context.assets.open("panvk.tar.gz").use { it.readBytes() }
        }.getOrNull() ?: return "The bundled copy is missing from this install, and the container could not download it."
        val encoder = java.util.Base64.getEncoder()
        val chunk = 384 * 1024
        Shell.su("${Ds.BIN} --name='$name' run 'rm -f /tmp/panvk.b64'", 30_000)
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(offset + chunk, bytes.size)
            val part = encoder.encodeToString(bytes.copyOfRange(offset, end))
            val r = Shell.su(
                "${Ds.BIN} --name='$name' run 'printf %s \"$part\" >> /tmp/panvk.b64'",
                60_000,
            )
            if (!r.ok) return "Pushing the bundled copy stopped at byte $offset: ${r.output.take(120)}"
            offset = end
        }
        val decode = Shell.su(
            "${Ds.BIN} --name='$name' run 'base64 -d /tmp/panvk.b64 > /tmp/panvk.tar.gz && echo __DECODED__'",
            120_000,
        ).output
        if (!decode.contains("__DECODED__")) return "The bundled copy did not decode inside the container."
        return null
    }
}
