package placesearch

import (
	"container/list"
	"sync"
	"time"
)

// cache keeps Nominatim's answers in memory for ttl, the oldest dropped beyond size. A timer
// set for the oldest entry's expiry drops it with no search coming, and each get and put drops
// what has expired too, so no search outlives ttl however quiet the service (the privacy
// policy's "up to a day"). Nothing is written to disk, so a deploy empties it.
type cache struct {
	mu    sync.Mutex
	size  int
	ttl   time.Duration
	clock func() time.Time
	order *list.List // front is the newest, so the back expires first
	items map[string]*list.Element
	timer *time.Timer // pending while the cache holds anything
}

// sweep drops the entries expired at now, from the back.
func (c *cache) sweep(now time.Time) {
	for last := c.order.Back(); last != nil && !now.Before(last.Value.(*cacheEntry).until); last = c.order.Back() {
		c.order.Remove(last)
		delete(c.items, last.Value.(*cacheEntry).key)
	}
	c.schedule()
}

type cacheEntry struct {
	key    string
	places []Place
	until  time.Time
}

// newCache's clock is what its timer measures expiry by, the same as get and put are given.
func newCache(size int, ttl time.Duration, clock func() time.Time) *cache {
	return &cache{size: size, ttl: ttl, clock: clock, order: list.New(), items: map[string]*list.Element{}}
}

// schedule sets the timer for the oldest entry's expiry, unless one is set or nothing is held.
// Called with mu held.
func (c *cache) schedule() {
	last := c.order.Back()
	if c.timer != nil || last == nil {
		return
	}
	c.timer = time.AfterFunc(last.Value.(*cacheEntry).until.Sub(c.clock()), c.expire)
}

// expire is the timer: it drops what has expired and sets the timer for what remains.
func (c *cache) expire() {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.timer = nil
	c.sweep(c.clock())
	c.schedule()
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
	c.schedule()
}
