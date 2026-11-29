package com.ridematch.location;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Creates the live driver indexes as Spring beans.
 *
 * Why a @Configuration instead of @Component on each class? The index classes are plain
 * Java with constructor settings (precision, capacity). Keeping Spring out of them means
 * the unit tests and the benchmark can simply call `new GeohashIndex(6)`.
 *
 * All three are kept up to date with every ping (see DriverIndexes), so you can switch
 * the active one at runtime and they all hold the same drivers.
 */
@Configuration
public class IndexConfig {

    @Bean
    public RedisGeoIndex redisGeoIndex(StringRedisTemplate redis) {
        return new RedisGeoIndex(redis, RedisGeoIndex.LIVE_KEY);
    }

    @Bean
    public GeohashIndex geohashIndex(@Value("${ridematch.index.geohash-precision:6}") int precision) {
        return new GeohashIndex(precision);
    }

    @Bean
    public QuadTreeIndex quadTreeIndex(@Value("${ridematch.index.quadtree-capacity:32}") int capacity) {
        return new QuadTreeIndex(capacity, 18);
    }
}
