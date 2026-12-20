package placesearch

import (
	"container/list"
	"sync"
	"time"
)

// cache keeps Nominatim's answers in memory for ttl, the oldest dropped beyond size. Each get
// and put first drops what has expired, so no search outlives ttl however quiet the service
// (the privacy policy's "up to a day"). Nothing is written to disk, so a deploy empties it.
type cache struct {
	mu    sync.Mutex
	size  int
	ttl   time.Duration
	order *list.List // front is the newest, so the back expires first
	items map[string]*list.Element
}

// sweep drops the entries expired at now, from the back.
func (c *cache) sweep(now time.Time) {
	for last := c.order.Back(); last != nil && !now.Before(last.Value.(*cacheEntry).until); last = c.order.Back() {
		c.order.Remove(last)
		delete(c.items, last.Value.(*cacheEntry).key)
	}
}

type cacheEntry struct {
	key    string
	places []Place
	until  time.Time
}

func newCache(size int, ttl time.Duration) *cache {
	return &cache{size: size, ttl: ttl, order: list.New(), items: map[string]*list.Element{}}
}

func (c *cache) get(key string, now time.Time) ([]Place, bool) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.sweep(now)
	el, ok := c.items[key]
	if !ok {
		return nil, false
	}
	return el.Value.(*cacheEntry).places, true
}

func (c *cache) put(key string, places []Place, now time.Time) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.sweep(now)
	if el, ok := c.items[key]; ok {
		el.Value = &cacheEntry{key: key, places: places, until: now.Add(c.ttl)}
		c.order.MoveToFront(el)
		return
	}
	c.items[key] = c.order.PushFront(&cacheEntry{key: key, places: places, until: now.Add(c.ttl)})
	for c.order.Len() > c.size {
		last := c.order.Back()
		c.order.Remove(last)
		delete(c.items, last.Value.(*cacheEntry).key)
	}
}
