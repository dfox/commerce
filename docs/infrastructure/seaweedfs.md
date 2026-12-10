# SeaweedFS

[← README](../../README.md)

Everything else the shop keeps goes through a topic, but a photo is a file of up to a few megabytes, and a topic keeps what it's given for good, on every node's copy. So a product holds only its photos' IDs, as [Photos](../design/domain.md#photos) explains, and the files go in a `PhotoStore`, a port in `domain.catalog.photo` that saves a photo under its ID, finds it, and says whether it's there. SeaweedFS is the store behind it.

## Speaking S3

SeaweedFS speaks S3, and `S3PhotoStore`, in `commerce-s3`, only uses what S3 has, so any store that speaks S3 would do. It talks to the store over S3's REST API with the JDK's own HTTP client, and `RequestSigner` signs each request itself, as AWS Signature Version 4 says, so each request is plain to see. Signing needs the time, so the store takes a clock, as the services do.

Each photo is an object in the `commerce-photos` bucket, named by its ID. A save that the store answers with a 404 makes the bucket, on whichever node gets there first, and puts the photo again. That's the first save, and also the first after SeaweedFS lost the bucket, such as when its volume was removed while the nodes ran, so no node has to remember that the bucket is there. A photo never changes and is never deleted, so the store never has to overwrite or remove one.

`main` finds the store from `S3_URL`, `S3_ACCESS_KEY` and `S3_SECRET_KEY`, and refuses to start without them.

## What it keeps

Unlike the search, the files can't be built again from the topics, so SeaweedFS keeps them in a volume in `compose.yaml`, which outlives `docker compose down`. `./reset.sh` deletes the bucket along with the topics, through SeaweedFS's own `weed shell`.

## Tests

`S3PhotoStoreTest` runs the store on SeaweedFS in a container, from `S3TestServer` in `commerce-s3`'s test fixtures. It checks that a photo comes back with its bytes and type, that an unknown photo isn't found before or after the bucket is made, that a store made again on the same bucket finds what was saved, and that a request signed with the wrong key is refused, so the signing is checked for real. Answers SeaweedFS can't be made to give on cue, such as a server error or a bucket lost between two saves, come from a stand-in server in the test. Every other module's tests mock the port.
