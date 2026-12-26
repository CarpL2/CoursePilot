package com.bilistudy.retrieval;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Float32 向量与 SQLite BLOB 编解码器及余弦相似度计算。
 */
public final class FloatVectorCodec {

    private FloatVectorCodec() {
    }

    public static byte[] toBytes(float[] vector) {
        if (vector == null || vector.length == 0) {
            return new byte[0];
        }
        ByteBuffer buf = ByteBuffer.allocate(vector.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        for (float v : vector) {
            buf.putFloat(v);
        }
        return buf.array();
    }

    public static float[] fromBytes(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return new float[0];
        }
        int dim = bytes.length / Float.BYTES;
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        float[] vec = new float[dim];
        for (int i = 0; i < dim; i++) {
            vec[i] = buf.getFloat();
        }
        return vec;
    }

    public static double cosineSimilarity(float[] a, float[] b) {
        if (a == null || b == null || a.length == 0 || a.length != b.length) {
            return 0.0;
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            normA += (double) a[i] * a[i];
            normB += (double) b[i] * b[i];
        }
        double denom = Math.sqrt(normA) * Math.sqrt(normB);
        return denom == 0.0 ? 0.0 : dot / denom;
    }
}
