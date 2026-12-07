package io.github.liqihua.groundedrun.knowledge;

/** Storage keys remain independent of the local filesystem or object-store endpoint. */
interface OriginalStore {
    void put(String bucket, String key, byte[] bytes);
    byte[] read(String bucket, String key);
}
