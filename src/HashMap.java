// A string-keyed map with a linked chain in each bucket.
public class HashMap<V> {
    private static final int INITIAL_CAPACITY = 16;

    // One mapping in a bucket chain.
    private static class Entry<V> {
        final String key;
        final int hash;
        V value;
        Entry<V> next;  // next node in the same bucket

        Entry(String key, int hash, V value, Entry<V> next) {
            this.key = key;
            this.hash = hash;
            this.value = value;
            this.next = next;
        }
    }

    private Entry<V>[] buckets = newBuckets(INITIAL_CAPACITY);
    private int size;

    public void put(String key, V value) {
        int hash = spread(key);  // hash of the key
        Entry<V> entry = find(key, hash);
        if (entry != null) {
            entry.value = value;  // key exists: replace the value only
            return;
        }
        if (size + 1 >= buckets.length - buckets.length / 4) {  // 75% full: double the table
            grow();
        }
        int bucket = bucketOf(hash, buckets.length);  // computed after grow, capacity may differ
        buckets[bucket] = new Entry<>(key, hash, value, buckets[bucket]);  // front of the chain
        size++;
    }

    public V get(String key) {
        Entry<V> entry = find(key, spread(key));
        return entry == null ? null : entry.value;
    }

    public boolean containsKey(String key) {
        return find(key, spread(key)) != null;
    }

    public V remove(String key) {
        int hash = spread(key);
        int bucket = bucketOf(hash, buckets.length);
        Entry<V> previous = null;
        Entry<V> entry = buckets[bucket];
        while (entry != null) {
            if (entry.hash == hash && entry.key.equals(key)) {
                if (previous == null) {
                    buckets[bucket] = entry.next;  // removing the first node
                } else {
                    previous.next = entry.next;  // unlink from the middle
                }
                size--;
                return entry.value;
            }
            previous = entry;
            entry = entry.next;
        }
        return null;
    }

    public int size() {
        return size;
    }

    public String[] keys() {
        String[] keys = new String[size];
        int index = 0;
        for (Entry<V> bucket : buckets) {
            for (Entry<V> entry = bucket; entry != null; entry = entry.next) {
                keys[index++] = entry.key;
            }
        }
        return keys;
    }

    public void clear() {
        buckets = newBuckets(INITIAL_CAPACITY);
        size = 0;
    }

    private Entry<V> find(String key, int hash) {
        Entry<V> entry = buckets[bucketOf(hash, buckets.length)];
        while (entry != null) {
            if (entry.hash == hash && entry.key.equals(key)) {  // compare hashes first, then keys
                return entry;
            }
            entry = entry.next;
        }
        return null;
    }

    private void grow() {
        Entry<V>[] larger = newBuckets(buckets.length * 2);  // twice as many buckets
        for (Entry<V> bucket : buckets) {
            Entry<V> entry = bucket;
            while (entry != null) {
                Entry<V> next = entry.next;  // save next before relinking
                int index = bucketOf(entry.hash, larger.length);  // the stored hash is reused
                entry.next = larger[index];  // move the node to its new bucket
                larger[index] = entry;
                entry = next;
            }
        }
        buckets = larger;
    }

    private static int spread(String key) {
        if (key == null) {
            throw new VcsException("Map key cannot be null");
        }
        int hash = key.hashCode();
        return hash ^ (hash >>> 16);  // mix high bits into low bits
    }

    private static int bucketOf(int hash, int capacity) {
        return hash & (capacity - 1);  // same as hash % capacity (power of two)
    }

    @SuppressWarnings("unchecked")
    private static <V> Entry<V>[] newBuckets(int capacity) {
        return (Entry<V>[]) new Entry<?>[capacity];
    }
}
