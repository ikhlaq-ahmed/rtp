# The same EndToEndId never appears twice in one PmtInf

When the pain.001 builder groups Payments into PmtInf blocks, it never puts two Payments with the same EndToEndId into one PmtInf. If needed, it splits the group into extra PmtInf blocks. The creditor sets EndToEndId and doesn't guarantee it is unique, and we don't know whether the Payment App echoes our InstrId in pain.002. With this rule, OrgnlPmtInfId plus OrgnlEndToEndId always identifies exactly one Payment, so matching doesn't depend on the other team's behaviour.
