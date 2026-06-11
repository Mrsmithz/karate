# Mock Server Benchmark 20260611T072953Z

| Variant | Protocol | RPS | Raw Output |
|---|---:|---:|---|

| tuned-hybrid | HTTP/2 | 2163.05 | runs/20260611T072953Z-tuned-hybrid-h2.txt |
| tuned-hybrid | HTTP/1.1 fallback | 6278.68 | runs/20260611T072953Z-tuned-hybrid-h1.txt |
| tuned-pure-netty | HTTP/2 | 2490.65 | runs/20260611T072953Z-tuned-pure-netty-h2.txt |

Hybrid JFR output: `runs/20260611T072953Z-tuned-hybrid.jfr`

Virtual-thread pinning check output: `runs/20260611T072953Z-virtual-thread-pinned.txt`

```bash
jfr print --events jdk.VirtualThreadPinned docs/benchmark/mock-server/runs/20260611T072953Z-tuned-hybrid.jfr
```
