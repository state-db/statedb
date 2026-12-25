### Pulumi `preview` — `shop-org/shop/dev`

**Succeeded**

**Resources:** `+1` create · `~1` update

**Plan:**

```diff
! ~  aws:rds/instance:Instance db  [tags.env]
+  aws:sns/topic:Topic alerts  [name]
```

**[View full preview in state-db →](https://statedb.example.invalid/shop-org/shop/dev/previews/run)**
