### Terraform `plan` — `shop-org/infra/prod`

> [!CAUTION]
> **This plan deletes or replaces 1 stateful resource. Data in it can be lost; check backups before applying.**
>
> **Destructive changes:** 1 replace · 1 delete
>
> - **replace** `aws_db_instance.main` · `aws:aws_db_instance` · **stateful** · forced by `engine`, `identifier`
> - **delete** `aws_iam_role.legacy` · `aws:aws_iam_role`

**Succeeded**

**Resources:** `~1` update · `-1` delete · `±1` replace

**Plan:**

```diff
-  aws:aws_iam_role aws_iam_role.legacy
@@ ±  aws:aws_db_instance aws_db_instance.main  [engine (replaces), identifier (replaces)] @@
! ~  aws:aws_security_group aws_security_group.db  [description]
```

**[View full plan in state-db →](https://statedb.example.invalid/shop-org/shop/dev/previews/run)**
