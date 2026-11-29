# Duplicate Inbound Files get no Status Report

A file is a duplicate if its SHA-256 matches a completed file, or if any of its Documents repeats an initiating party + MsgId we have already received (MsgIds are unique per sender, not globally). A duplicate is recorded in `inbound_file` as REJECTED_DUPLICATE, with `duplicate_of_file_id` pointing at the original where known, and a DUPLICATE_FILE exception case is opened. No pain.014 is sent: a group-level RJCT would carry the same OrgnlMsgId as the original, which we may already have accepted, so the creditor couldn't tell which one was being rejected.

One exception: an exact re-delivery of a file whose ingest never completed (status still RECEIVED) resumes that ingest instead of being called a duplicate. This is how a crashed load recovers.
