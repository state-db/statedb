### Pulumi `preview` — `shop-org/shop/dev`

> [!WARNING]
> **Destructive changes:** 1 delete
>
> - **delete** `legacy-alerts` · `aws:sns/topic:Topic`

**Succeeded**

**Resources:** `+1` create · `-1` delete

**Plan:**

```diff
-  aws:sns/topic:Topic legacy-alerts
+  aws:sns/topic:Topic alerts  [name]
```

**[View full preview in state-db →](https://statedb.example.invalid/shop-org/shop/dev/previews/run)**
