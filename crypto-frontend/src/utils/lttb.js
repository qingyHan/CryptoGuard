/**
 * Largest-Triangle-Three-Buckets (LTTB) 降采样算法
 *
 * 当 K 线数据量超过屏幕像素宽度时，直接渲染会产生严重的视觉混叠和性能下降。
 * LTTB 通过在每个桶中选择"视觉面积最大"的三角形顶点，保留数据的视觉特征。
 *
 * @see https://skemman.is/bitstream/1946/15343/3/SS_MSthesis.pdf
 *
 * @param {Array<{x: number, y: number}>} data  原始数据点数组（必须按 x 升序）
 * @param {number} threshold 目标点数（通常等于图表宽度像素数）
 * @returns {Array<{x: number, y: number}>} 降采样后的数据
 */
export function lttbDownsample(data, threshold) {
  if (!data || data.length <= threshold || threshold < 3) {
    return data
  }

  const sampled = []
  const bucketSize = (data.length - 2) / (threshold - 2)

  // 始终保留第一个点
  sampled.push(data[0])

  let prevIndex = 0

  for (let i = 0; i < threshold - 2; i++) {
    // 当前桶的范围
    const bucketStart = Math.floor((i + 0) * bucketSize) + 1
    const bucketEnd = Math.min(Math.floor((i + 1) * bucketSize) + 1, data.length - 1)

    // 下一个桶的平均值（用于三角形面积计算）
    const nextBucketStart = Math.floor((i + 1) * bucketSize) + 1
    const nextBucketEnd = Math.min(Math.floor((i + 2) * bucketSize) + 1, data.length - 1)

    let avgX = 0
    let avgY = 0
    const nextBucketLen = nextBucketEnd - nextBucketStart + 1

    for (let j = nextBucketStart; j <= nextBucketEnd; j++) {
      avgX += data[j].x
      avgY += data[j].y
    }
    avgX /= nextBucketLen
    avgY /= nextBucketLen

    // 在当前桶中选取面积最大的点
    let maxArea = -1
    let maxAreaIndex = bucketStart

    const prevX = data[prevIndex].x
    const prevY = data[prevIndex].y

    for (let j = bucketStart; j <= bucketEnd; j++) {
      // 三角形面积 = 0.5 * |x1(y2-y3) + x2(y3-y1) + x3(y1-y2)|
      const area = Math.abs(
        (prevX - avgX) * (data[j].y - prevY) -
        (prevX - data[j].x) * (avgY - prevY)
      )
      if (area > maxArea) {
        maxArea = area
        maxAreaIndex = j
      }
    }

    sampled.push(data[maxAreaIndex])
    prevIndex = maxAreaIndex
  }

  // 始终保留最后一个点
  sampled.push(data[data.length - 1])

  return sampled
}

/**
 * 对 K 线 OHLCV 数据进行 LTTB 降采样
 *
 * 使用收盘价(close)作为 y 轴代表值进行降采样，
 * 但保留完整的 OHLCV 记录。
 *
 * @param {Array<Object>} klines K 线数据数组，需包含 openTime 和 close 字段
 * @param {number} maxPoints 最大输出点数
 * @returns {Array<Object>} 降采样后的 K 线数组
 */
export function downsampleKlines(klines, maxPoints = 800) {
  if (!klines || klines.length <= maxPoints) {
    return klines
  }

  // 构建 {x, y, original} 结构
  const data = klines.map((k, idx) => ({
    x: k.openTime ? new Date(k.openTime).getTime() : idx,
    y: Number(k.close ?? k.closePrice ?? k.close_price) || 0,
    original: k
  }))

  const sampled = lttbDownsample(data, maxPoints)
  return sampled.map(d => d.original)
}
