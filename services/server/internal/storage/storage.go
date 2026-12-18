// Package storage wraps the S3-compatible object store (RustFS locally, R2 in production —
// docs/ARCHITECTURE.md §2). minio-go rather than the AWS SDK: it is built for any
// S3-compatible endpoint and pulls in far less than aws-sdk-go-v2 for the few operations
// here.
package storage

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net"
	"net/url"
	"sync"
	"time"

	"github.com/minio/minio-go/v7"
	"github.com/minio/minio-go/v7/pkg/credentials"
)

type Store struct {
	client *minio.Client
	bucket string
}

func New(endpoint, accessKey, secretKey, bucket string) (*Store, error) {
	return newStore(endpoint, accessKey, secretKey, bucket, stallTimeout)
}

func newStore(endpoint, accessKey, secretKey, bucket string, stall time.Duration) (*Store, error) {
	u, err := url.Parse(endpoint)
	if err != nil {
		return nil, fmt.Errorf("storage: parse endpoint: %w", err)
	}
	secure := u.Scheme == "https"
	host := u.Host
	if host == "" {
		host = u.Path // endpoint given without a scheme
	}

	// minio's own transport keeps 16 idle connections to the store. A fog render has up to
	// about 128 requests in flight (16 tiles side by side, each fetching its children at once,
	// internal/fog's renderParallelism), and every one past those 16 would open a connection and
	// close it after, each a TLS handshake to R2.
	transport, err := minio.DefaultTransport(secure)
	if err != nil {
		return nil, fmt.Errorf("storage: transport: %w", err)
	}
	transport.MaxIdleConnsPerHost = 128
	dial := transport.DialContext
	transport.DialContext = func(ctx context.Context, network, addr string) (net.Conn, error) {
		c, err := dial(ctx, network, addr)
		if err != nil {
			return nil, err
		}
		return stallConn{Conn: c, timeout: stall}, nil
	}
	client, err := minio.New(host, &minio.Options{
		Creds:     credentials.NewStaticV4(accessKey, secretKey, ""),
		Secure:    secure,
		Transport: countingTransport{next: transport, bucket: bucket},
	})
	if err != nil {
		return nil, fmt.Errorf("storage: new client: %w", err)
	}
	return &Store{client: client, bucket: bucket}, nil
}

// stallTimeout is how long a connection to the store may go without a byte moving either way
// before a read or write on it fails. The transport's ResponseHeaderTimeout starts only once
// the request body is written, so without this a store that stops reading the body holds the
// request forever.
const stallTimeout = 2 * time.Minute

// stallConn fails a read or write once nothing has moved either way for timeout. Each
// call pushes the deadline back, and a write pushes both, also once it returns: the transport keeps a read waiting on
// the connection from the moment it opens or goes idle, and that read must not run out while
// the request body is still going out.
type stallConn struct {
	net.Conn
	timeout time.Duration
}

func (c stallConn) Read(p []byte) (int, error) {
	if err := c.Conn.SetReadDeadline(time.Now().Add(c.timeout)); err != nil {
		return 0, err
	}
	return c.Conn.Read(p)
}

func (c stallConn) Write(p []byte) (int, error) {
	if err := c.Conn.SetDeadline(time.Now().Add(c.timeout)); err != nil {
		return 0, err
	}
	n, err := c.Conn.Write(p)
	if n > 0 && err == nil {
		err = c.Conn.SetDeadline(time.Now().Add(c.timeout)) // a write blocks until the store takes the bytes
	}
	return n, err
}

// EnsureBucket creates the bucket if it doesn't exist yet — a local-dev convenience; R2
// buckets are provisioned out of band in production.
func (s *Store) EnsureBucket(ctx context.Context) error {
	ok, err := s.client.BucketExists(ctx, s.bucket)
	if err != nil {
		return fmt.Errorf("storage: bucket exists check: %w", err)
	}
	if ok {
		return nil
	}
	if err := s.client.MakeBucket(ctx, s.bucket, minio.MakeBucketOptions{}); err != nil {
		return fmt.Errorf("storage: make bucket: %w", err)
	}
	return nil
}

// Put streams r to key, not buffering the payload in memory — size must be known (the
// multipart upload's Content-Length for that part) since PutObject needs it up front for a
// non-chunked PUT; -1 falls back to a slower multipart-streaming upload.
func (s *Store) Put(ctx context.Context, key string, r io.Reader, size int64) error {
	_, err := s.client.PutObject(ctx, s.bucket, key, r, size, minio.PutObjectOptions{
		ContentType: "application/octet-stream",
	})
	if err != nil {
		return fmt.Errorf("storage: put %s: %w", key, err)
	}
	return nil
}

// Remove deletes a single object by its exact key — the single-object counterpart to
// RemoveByPrefix below, for a caller (avatar removal) that already knows the one key to
// delete rather than a prefix to list and bulk-delete.
func (s *Store) Remove(ctx context.Context, key string) error {
	if err := s.client.RemoveObject(ctx, s.bucket, key, minio.RemoveObjectOptions{}); err != nil {
		return fmt.Errorf("storage: remove %s: %w", key, err)
	}
	return nil
}

func (s *Store) Get(ctx context.Context, key string) (io.ReadCloser, error) {
	obj, err := s.client.GetObject(ctx, s.bucket, key, minio.GetObjectOptions{})
	if err != nil {
		return nil, fmt.Errorf("storage: get %s: %w", key, err)
	}
	return obj, nil
}

// Open is Get for a caller that needs to seek — http.ServeContent, serving a download with
// Range support (a resumed download of a data export). Seeking to the end asks the store
// for the object's size.
func (s *Store) Open(ctx context.Context, key string) (io.ReadSeekCloser, error) {
	obj, err := s.client.GetObject(ctx, s.bucket, key, minio.GetObjectOptions{})
	if err != nil {
		return nil, fmt.Errorf("storage: open %s: %w", key, err)
	}
	return obj, nil
}

// RemoveByPrefix deletes every object under prefix — an account's raw/{userID}/, fog/{userID}/
// or photos/{userID}/, or an export's parts — in one call rather than tracking every key
// written under it.
func (s *Store) RemoveByPrefix(ctx context.Context, prefix string) error {
	return s.RemoveByPrefixExcept(ctx, prefix, nil)
}

// RemoveByPrefixExcept is RemoveByPrefix sparing every object whose key keep reports true for —
// the account purge's photos, whose files a copied Trip's rows in another account still use.
// A nil keep spares nothing.
//
// A listing that fails partway is an error too, so a caller never takes a prefix as emptied
// while objects under it may remain.
func (s *Store) RemoveByPrefixExcept(ctx context.Context, prefix string, keep func(key string) bool) error {
	objectsCh := make(chan minio.ObjectInfo)
	// The listing's first error, and whether it ran to its end. Locked, since a cancelled ctx
	// can end RemoveObjects while the listing is still running.
	var listMu sync.Mutex
	var listErr error
	var listed bool
	go func() {
		defer close(objectsCh)
		for obj := range s.client.ListObjects(ctx, s.bucket, minio.ListObjectsOptions{Prefix: prefix, Recursive: true}) {
			if obj.Err != nil {
				listMu.Lock()
				if listErr == nil {
					listErr = fmt.Errorf("storage: list %s: %w", prefix, obj.Err)
				}
				listMu.Unlock()
				continue
			}
			if keep != nil && keep(obj.Key) {
				continue
			}
			select {
			case objectsCh <- obj:
			case <-ctx.Done():
				return
			}
		}
		listMu.Lock()
		listed = true
		listMu.Unlock()
	}()

	var firstErr error
	for result := range s.client.RemoveObjects(ctx, s.bucket, objectsCh, minio.RemoveObjectsOptions{}) {
		if result.Err != nil && firstErr == nil {
			firstErr = fmt.Errorf("storage: remove %s: %w", result.ObjectName, result.Err)
		}
	}
	listMu.Lock()
	defer listMu.Unlock()
	switch {
	case listErr != nil:
		return listErr
	case firstErr != nil:
		return firstErr
	case !listed:
		return fmt.Errorf("storage: list %s cut short: %w", prefix, context.Cause(ctx))
	default:
		return nil
	}
}

// IsNotFound reports whether err is the store saying the object doesn't exist.
func IsNotFound(err error) bool {
	var resp minio.ErrorResponse
	return errors.As(err, &resp) && resp.Code == "NoSuchKey"
}
