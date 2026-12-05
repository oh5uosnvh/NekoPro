package speedtest

import (
	"context"
	"crypto/tls"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/http/httptrace"
	"sync"
	"time"
)

const UrlTestStandard_RTT = 0
const UrlTestStandard_Handshake = 1
const UrlTestStandard_FisrtHandshake = 2

func UrlTest(client *http.Client, link string, timeout int32, standard int) (int32, error) {
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeout)*time.Millisecond)
	defer cancel()
	return UrlTestContext(ctx, client, link, standard)
}

// UrlTestContext measures response headers without following redirects. The
// caller's context limits both requests together, including dial, DNS, and TLS.
func UrlTestContext(ctx context.Context, client *http.Client, link string, standard int) (int32, error) {
	if client == nil {
		return 0, fmt.Errorf("no client")
	}
	defer client.CloseIdleConnections()

	client.CheckRedirect = func(req *http.Request, via []*http.Request) error {
		return http.ErrUseLastResponse
	}

	var times int

	switch standard {
	case UrlTestStandard_FisrtHandshake:
		times = 1
	case UrlTestStandard_Handshake:
		times = 2
		rt := client.Transport.(*http.Transport)
		rt.DisableKeepAlives = true
	case UrlTestStandard_RTT:
		times = 2
	default:
		return 0, errors.New("unknown urltest standard")
	}

	req, err := http.NewRequestWithContext(ctx, "GET", link, nil)
	if err != nil {
		return 0, err
	}

	var elapsed time.Duration
	for i := 0; i < times; i++ {
		start := time.Now()
		// httptrace hooks may run concurrently or after Client.Do returns. Give
		// each sample its own trace so late hooks cannot change another sample.
		var mu sync.Mutex
		var headers, firstByte time.Time
		trace := &httptrace.ClientTrace{
			TLSHandshakeDone: func(tls.ConnectionState, error) {
				mu.Lock()
				if headers.IsZero() {
					headers = time.Now()
				}
				mu.Unlock()
			},
			WroteHeaders: func() {
				mu.Lock()
				headers = time.Now()
				mu.Unlock()
			},
			GotFirstResponseByte: func() {
				mu.Lock()
				firstByte = time.Now()
				mu.Unlock()
			},
		}
		sample := req.WithContext(httptrace.WithClientTrace(req.Context(), trace))
		resp, err := client.Do(sample)
		if err != nil {
			return 0, err
		}
		mu.Lock()
		from, to := start, firstByte
		if standard == UrlTestStandard_RTT && !headers.IsZero() &&
			(firstByte.IsZero() || !headers.After(firstByte)) {
			from = headers
		}
		if to.IsZero() {
			to = time.Now()
		}
		mu.Unlock()
		resp.Body.Close()
		elapsed = to.Sub(from)
	}
	return int32(elapsed.Milliseconds()), nil
}

func TcpPing(address string, timeout int32) (ms int32, err error) {
	startTime := time.Now()
	c, err := net.DialTimeout("tcp", address, time.Duration(timeout)*time.Millisecond)
	endTime := time.Now()
	if err == nil {
		ms = int32(endTime.Sub(startTime).Milliseconds())
		c.Close()
	}
	return
}
