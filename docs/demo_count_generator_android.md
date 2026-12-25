# Android 计数兜底随机算法（Demo 文档）

当服务端未下发计数（为 `null` 或 `<= 0`）时，基于内容 ID 生成**确定性分档基数**，保证跨页面、重启 App 数值完全一致且不占用本地存储。

---

## 1. 算法规则

1. **服务端优先**：`remoteCount > 0` 时直接返回服务端值。
2. **双独立 `CRC32` 哈希**（UTF-8 无符号 32 位整数）：
   - 分档哈希：`tierHash = crc32(itemId)`
   - 档内偏移哈希：`stepHash = crc32(itemId + "#step")`
3. **长尾分档映射**（`slot = tierHash % 100`）：

| 档位 | 占比 | `slot` 范围 | 区间 |
| :--- | :---: | :---: | :--- |
| 常规 | 70% | `0 .. 69` | `500,000 ~ 649,999` (`500K ~ 650K`) |
| 较热 | 25% | `70 .. 94` | `650,000 ~ 949,999` (`650K ~ 950K`) |
| 爆款 | 5% | `95 .. 99` | `950,000 ~ 1,599,999` (`950K ~ 1.6M`) |

4. **交互增量与格式化**：
   - 用户已操作（如收藏/点赞）时在基数上 `+1`；
   - 使用 `Locale.US` 格式化为 `K` / `M`（保留 1 位小数并去掉末尾 `.0`，`>= 999,950` 进位为 `M`）。

---

## 2. Android Demo 参考代码

```kotlin
package com.example.demo.counter

import java.util.Locale
import java.util.zip.CRC32

object DemoCountGenerator {

    private const val TIER_LOW_START = 500_000L
    private const val TIER_LOW_RANGE = 150_000L

    private const val TIER_MID_START = 650_000L
    private const val TIER_MID_RANGE = 300_000L

    private const val TIER_TOP_START = 950_000L
    private const val TIER_TOP_RANGE = 650_000L

    private const val STEP_SALT = "#step"

    fun computeBase(itemId: String, remoteCount: Long? = null): Long {
        if (remoteCount != null && remoteCount > 0L) return remoteCount
        val key = itemId.trim()
        if (key.isEmpty()) return TIER_LOW_START

        val tierHash = unsignedCrc32(key)
        val stepHash = unsignedCrc32(key + STEP_SALT)
        val slot = (tierHash % 100L).toInt()

        return when {
            slot < 70 -> TIER_LOW_START + (stepHash % TIER_LOW_RANGE)
            slot < 95 -> TIER_MID_START + (stepHash % TIER_MID_RANGE)
            else -> TIER_TOP_START + (stepHash % TIER_TOP_RANGE)
        }
    }

    fun computeTotal(itemId: String, active: Boolean, remoteCount: Long? = null): Long {
        return computeBase(itemId, remoteCount) + if (active) 1L else 0L
    }

    fun formatShort(value: Long): String {
        val safe = value.coerceAtLeast(0L)
        return when {
            safe >= 999_950L -> formatUnit(safe / 1_000_000.0, "M")
            safe >= 1_000L -> formatUnit(safe / 1_000.0, "K")
            else -> safe.toString()
        }
    }

    private fun formatUnit(num: Double, unit: String): String {
        val raw = String.format(Locale.US, "%.1f", num)
        val trimmed = if (raw.endsWith(".0")) raw.dropLast(2) else raw
        return trimmed + unit
    }

    private fun unsignedCrc32(text: String): Long {
        val crc32 = CRC32()
        crc32.update(text.toByteArray(Charsets.UTF_8))
        return crc32.value and 0xFFFF_FFFFL
    }
}
```

### 使用示例

```kotlin
// 服务端无计数时走兜底基数，有计数时优先使用服务端值
val total = DemoCountGenerator.computeTotal(
    itemId = "demo_item_1001",
    active = isSelected,
    remoteCount = serverCount,
)
val label = DemoCountGenerator.formatShort(total) // 如 "532.4K" 或 "1.2M"
```

---

## 3. 复用注意

- 如需为同一内容同时生成多维计数（如点赞、播放、收藏），将 `STEP_SALT` 替换为不同盐值即可彼此独立。
- 不要把易变字段（时间、列表位置、JVM `String.hashCode()`）混入哈希输入，以免出现跨页或重启后数字回落。
