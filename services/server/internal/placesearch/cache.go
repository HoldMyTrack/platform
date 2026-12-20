package placesearch

import (
	"container/list"
	"sync"
	"time"
)

// cache keeps Nominatim's answers in memory for ttl, the least recently used dropped beyond
// size. Nothing is written to disk, so a deploy empties it.
type cache struct {
	mu    sync.Mutex
	size  int
	ttl   time.Duration
	order *list.List // front is the most recently used
	items map[string]*list.Element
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
	el, ok := c.items[key]
	if !ok {
		return nil, false
	}
	e := el.Value.(*cacheEntry)
	if !now.Before(e.until) {
		c.order.Remove(el)
		delete(c.items, key)
		return nil, false
	}
	c.order.MoveToFront(el)
	return e.places, true
}

func (c *cache) put(key string, places []Place, now time.Time) {
	c.mu.Lock()
	defer c.mu.Unlock()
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
