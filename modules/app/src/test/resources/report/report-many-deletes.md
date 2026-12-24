### Terraform `plan` — `shop-org/infra/prod`

> [!CAUTION]
> **This plan deletes or replaces 1 stateful resource. Data in it can be lost; check backups before applying.**
>
> **Destructive changes:** 13 deletes
>
> - **delete** `aws_s3_bucket.archive` · `aws:aws_s3_bucket` · **stateful**
> - **delete** `aws_iam_policy.p00` · `aws:aws_iam_policy`
> - **delete** `aws_iam_policy.p01` · `aws:aws_iam_policy`
> - **delete** `aws_iam_policy.p02` · `aws:aws_iam_policy`
> - **delete** `aws_iam_policy.p03` · `aws:aws_iam_policy`
> - **delete** `aws_iam_policy.p04` · `aws:aws_iam_policy`
> - **delete** `aws_iam_policy.p05` · `aws:aws_iam_policy`
> - **delete** `aws_iam_policy.p06` · `aws:aws_iam_policy`
> - **delete** `aws_iam_policy.p07` · `aws:aws_iam_policy`
> - **delete** `aws_iam_policy.p08` · `aws:aws_iam_policy`
> - and 3 more

**Succeeded**

**Resources:** `-13` delete

**Plan:**

```diff
-  aws:aws_iam_policy aws_iam_policy.p00
-  aws:aws_iam_policy aws_iam_policy.p01
-  aws:aws_iam_policy aws_iam_policy.p02
-  aws:aws_iam_policy aws_iam_policy.p03
-  aws:aws_iam_policy aws_iam_policy.p04
-  aws:aws_iam_policy aws_iam_policy.p05
-  aws:aws_iam_policy aws_iam_policy.p06
-  aws:aws_iam_policy aws_iam_policy.p07
-  aws:aws_iam_policy aws_iam_policy.p08
-  aws:aws_iam_policy aws_iam_policy.p09
-  aws:aws_iam_policy aws_iam_policy.p10
-  aws:aws_iam_policy aws_iam_policy.p11
-  aws:aws_s3_bucket aws_s3_bucket.archive
```

**[View full plan in state-db →](https://statedb.example.invalid/shop-org/shop/dev/previews/run)**
