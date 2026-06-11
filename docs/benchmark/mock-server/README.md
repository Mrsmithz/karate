# Mock Server Performance Benchmark

This benchmark compares three mock-server variants under the same Docker resource limits:

- `baseline-old`: an externally supplied old Karate image.
- `tuned-hybrid`: the local build using Netty for I/O and virtual threads for request handling.
- `tuned-pure-netty`: the local build using Netty event-loop request handling.

## Run

Set the baseline image, then run:

```bash
export KARATE_BASELINE_IMAGE=your-registry/karate:old
cd docs/benchmark/mock-server
./run.sh
```

The script writes:

- `runs/<timestamp>.json`: raw machine-readable results.
- `runs/<timestamp>.md`: human-readable run report.
- `latest.md`: summary for the newest run.

The benchmark client connects to `localhost` by default. Override with `KARATE_BENCH_HOST=host.docker.internal` or another host name if your Docker setup does not publish ports on local loopback.

## Notes

- Server containers default to `cpus: "1.0"` and `mem_limit: 512m`.
- HTTPS mock servers prefer HTTP/2 via ALPN and fall back to HTTP/1.1.
- The hybrid run records JFR data so `jdk.VirtualThreadPinned` events can be checked.
