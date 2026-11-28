# User Services: Saved Places, Folders & Reviews

Two managers act on behalf of a **signed-in Yarrow user** over the gateway's map-service API:

- `SavedPlacesManager` - the user's saved places (home, work, favourites) and the folders that
  group them (`/api/map-service/places`, `/api/map-service/folders`).
- `FeedbackManager` - reviews (a 1-5 star rating plus optional text) of places, routes, stops and
  trips, and their average rating (`/api/map-service/feedback`).

`MapEditorManager` ([Map Editor](map-editor.md)) follows the same token model.

Requires the SDK dependency (`io.github.inagamjanov:yarrow-map-sdk:2.0.0` from `mavenCentral()`)
and a one-time `YarrowMaps.configure(accessToken = "yarrow_live_sk_...")` in `Application.onCreate`.
See [Getting Started](getting-started.md).

```kotlin
import uz.yarrow.map_sdk.core.YarrowError
import uz.yarrow.map_sdk.model.Coordinate
import uz.yarrow.map_sdk.model.Feedback
import uz.yarrow.map_sdk.model.FeedbackRating
import uz.yarrow.map_sdk.model.FeedbackTarget
import uz.yarrow.map_sdk.model.SavedPlace
import uz.yarrow.map_sdk.model.SavedPlaceFolder
import uz.yarrow.map_sdk.model.SavedPlaceType
import uz.yarrow.map_sdk.service.FeedbackManager
import uz.yarrow.map_sdk.service.MapEditorManager
import uz.yarrow.map_sdk.service.SavedPlacesManager
import uz.yarrow.map_sdk.support.JsonValue
```

## Signed-in user services

Each manager is created with an authorization callback. The callback is called before **every**
request and returns the user's current access token, or `null` when no one is signed in, so a
refreshed token is picked up without recreating the managers. `(token: String)` is a shorthand for
a fixed token. The project key from `configure` is still sent as `api_key`.

```kotlin
val accessToken: () -> String? = { session.accessToken }

val saved = SavedPlacesManager(accessToken)
val feedback = FeedbackManager(accessToken)
val editor = MapEditorManager(accessToken)

val fixed = FeedbackManager(token = "eyJ...")   // fixed-token shorthand (same on all three)
```

**How the token is sent.** The gateway's OpenAPI spec declares every map-editor and map-service
operation with both an `HTTPBearer` scheme and an optional `access_token` cookie, and the live
gateway accepts either one, so the SDK sends the token both ways on every user-authorized request:

```http
Authorization: Bearer <token>
Cookie: access_token=<token>
```

- **Pass the raw token.** A leading `"Bearer "` is stripped, so passing the full header value also
  works; it never becomes `Bearer Bearer ...`.
- **No stored cookies.** The SDK's HTTP client keeps no cookie jar, so a stale `access_token`
  cookie can never stand in for the token you supply.
- **Cookie-unsafe tokens use the header only.** A token with characters a cookie cannot hold
  (spaces, quotes, commas, semicolons, backslashes, control characters) is sent only as the bearer
  header. JWTs are always cookie-safe.
- **No token, no credentials.** A `null` or blank token sends neither header.

**Auth errors (observed live).**

| Situation | Gateway response | Thrown |
|---|---|---|
| No token (the callback returns `null`) | `401 {"detail":"Not authenticated"}` | `YarrowError.Http(401, "Not authenticated")` |
| Invalid or expired token | `502 {"detail":"Auth service unavailable"}` | `YarrowError.Http(502, "Auth service unavailable")` |

The gateway currently reports a bad or expired token as `502`, not `401`. Until that changes, treat
a `502` from these managers like a `401`: ask the user to sign in again. There is no fallback host
for these endpoints, so every call is exactly one request.

**Responses.** The spec documents request bodies only, and no response could be observed without a
user session, so these managers decode leniently: keys in `snake_case` or `camelCase`, ids as
numbers or strings, lists raw or wrapped (`{"data": ...}`, `{"folders": [...]}`), and missing fields
replaced by the defaults documented on each model.

- **No invented data.** A list in a shape the SDK cannot read throws `YarrowError.Decoding` rather
  than reading as "nothing saved". Only an empty response gives `[]`: `null`, `[]`, `{}`, an empty
  list under its key, or a body with nothing but paging fields.
- **Empty bodies.** Every delete succeeds on any 2xx, including an empty body.
- **`success: false`.** A 2xx body such as `{"success": false, "message": "Folder not found"}` is
  an error: `YarrowError.Http(200, "Folder not found")`.

Every function is `suspend` and has a callback overload that delivers a
[`YarrowResult`](error-handling.md) on the main thread.

## SavedPlacesManager

| Function | Returns | Endpoint |
|---|---|---|
| `folders()` | `List<SavedPlaceFolder>` | `GET /api/map-service/folders` |
| `createFolder(name, description = null, isShownOnMap = true)` | `SavedPlaceFolder?` | `POST /api/map-service/folders` |
| `updateFolder(id, name = null, description = null, isShownOnMap = null)` | `SavedPlaceFolder?` | `PATCH /api/map-service/folders/{id}` |
| `deleteFolder(id)` | `Unit` | `DELETE /api/map-service/folders/{id}` |
| `places(inFolder = null)` | `List<SavedPlace>` | `GET /api/map-service/places[?folder_id=]` |
| `savePlace(name, at, type = CUSTOM, address = null, folderId = null)` | `SavedPlace?` | `POST /api/map-service/places` |
| `updatePlace(id, folderId, name = null, type = null, coordinate = null, address = null)` | `SavedPlace?` | `PATCH /api/map-service/places/{id}` |
| `deletePlace(id)` | `Unit` | `DELETE /api/map-service/places/{id}` |

```kotlin
val saved = SavedPlacesManager { session.accessToken }

viewModelScope.launch {
    try {
        // Folders
        val folders: List<SavedPlaceFolder> = saved.folders()
        val trips = saved.createFolder(name = "Work trips", description = "Client offices", isShownOnMap = true)
        saved.updateFolder(id = folder.id, name = "Clients")          // only non-null fields are sent
        saved.updateFolder(id = folder.id, isShownOnMap = false)
        saved.deleteFolder(id = folder.id)

        // Places
        saved.savePlace(name = "Home", at = homeCoord, type = SavedPlaceType.HOME)
        val office = saved.savePlace(
            name = "Office", at = officeCoord, type = SavedPlaceType.WORK,
            address = "Amir Temur 1", folderId = trips?.id,
        )
        val places: List<SavedPlace> = saved.places()
        val inFolder = saved.places(inFolder = folder.id)
        saved.updatePlace(id = place.id, folderId = place.folderId, name = "HQ")   // keep its folder
        saved.updatePlace(id = place.id, folderId = otherFolder.id)                // move it
        saved.deletePlace(id = place.id)
    } catch (e: YarrowError) {
        // Http(401 / 502): sign in again; Decoding: an unreadable list; Unsupported: a bad coordinate
    }
}

saved.folders { result -> result.onSuccess { folders -> show(folders) } }   // callback form
```

- **`updatePlace` always sends a `folderId`.** The backend's `UpdatePlaceSchema` makes `folder_id`
  a mandatory integer on every update, so the parameter has no default. Pass `place.folderId` to
  keep the place where it is, or another folder's id to move it. `null` (a place outside any
  folder) is sent as `0`, protobuf's "no folder", the same value the SDK reads back as
  `folderId == null`. That the backend stores `0` as "no folder" awaits backend confirmation.
- **Partial updates.** `updateFolder` and `updatePlace` send only the non-`null` arguments; omitted
  fields stay unchanged. `coordinate` sends both `lat` and `lng`. The SDK never sends `null`.
- **Return values.**
  - **Create** (`createFolder`, `savePlace`) returns the new object. When the response echoes only
    the new id, the rest is filled in from the request. It returns `null` when the response carries
    no id (an acknowledgement such as `{"message": "Folder created"}`).
  - **Update** returns the object only when the response echoes it in full, `null` otherwise:
    reload with `folders()` or `places(inFolder)` then.
  - **Delete** succeeds on any 2xx.
- **Lists.** `folders()` and `places(inFolder)` throw `YarrowError.Decoding` for a response they
  cannot read (for example the folder itself without its places) rather than returning `[]`.
- **Folder contents.** `SavedPlaceFolder.places` is filled only when the backend embeds the places
  in the folder list. Otherwise load them with `places(inFolder)`.
- **Coordinates.** `savePlace` and `updatePlace` check the coordinate before sending: a NaN or
  infinite value, or one outside the backend's +-90 latitude / +-180 longitude, throws
  `YarrowError.Unsupported` and no request is made. The limits themselves are valid.

### Models

`SavedPlaceType` is `HOME`, `WORK` or `CUSTOM` (wire values `PLACE_TYPE_HOME`, `PLACE_TYPE_WORK`,
`PLACE_TYPE_CUSTOM`; `SavedPlaceType.fromWire(value)` also reads `"home"` or `"HOME"`).

| `SavedPlace` | Type | Notes |
|---|---|---|
| `id` | `Int` | Pass to `updatePlace` / `deletePlace` |
| `type` | `SavedPlaceType` | A missing or unknown wire value reads as `CUSTOM`, so a newer enum member never hides the place |
| `name` | `String` | Empty when the backend omits it |
| `coordinate` | `Coordinate?` | `null` only without a recognizable coordinate (`lat`/`lng`, a nested `location`, or a GeoJSON point) |
| `address` | `String?` | Free-form address text |
| `folderId` | `Int?` | `null` outside any folder (no `folder_id`, or protobuf's unset `0`) |
| `createdAt`, `updatedAt` | `Instant?` | When the backend reports them |

| `SavedPlaceFolder` | Type | Notes |
|---|---|---|
| `id` | `Int` | Use as `folderId` when saving places, and for update / delete |
| `name` | `String` | Empty when the backend omits it |
| `description` | `String?` | Optional free-form description |
| `isShownOnMap` | `Boolean` | `is_show_up` on the wire. A list row without the field reads as `false`: the gateway drops protobuf default values, and `false` is the only one that gets dropped |
| `places` | `List<SavedPlace>` | Embedded places, when the backend sends them |
| `createdAt`, `updatedAt` | `Instant?` | When the backend reports them |

## FeedbackManager

Reading ratings also requires a signed-in user: the spec puts every map-service endpoint behind
`HTTPBearer`.

| Function | Returns | Endpoint |
|---|---|---|
| `submitFeedback(target, rating, text = null, properties = null)` | `Feedback?` | `POST /api/map-service/feedback` |
| `feedback(target)` | `List<Feedback>` | `GET /api/map-service/feedback/object?object_type=&object_id=` |
| `rating(target)` | `FeedbackRating` | `GET /api/map-service/feedback/rating?object_type=&object_id=` |
| `myFeedback()` | `List<Feedback>` | `GET /api/map-service/feedback/me` |
| `allFeedback()` | `List<Feedback>` | `GET /api/map-service/feedback` |
| `updateFeedback(id, rating = null, text = null)` | `Feedback?` | `PATCH /api/map-service/feedback/{id}` |
| `deleteFeedback(id)` | `Unit` | `DELETE /api/map-service/feedback/{id}` |

```kotlin
val feedback = FeedbackManager { session.accessToken }

// What is reviewed: FeedbackTarget.place(YPlace.id), .route(id), .stop(id), .trip(id)
val target = FeedbackTarget.place(place.id)

viewModelScope.launch {
    feedback.submitFeedback(target, rating = 5, text = "Great pharmacy")
    feedback.submitFeedback(target, rating = 4, properties = mapOf("visited" to JsonValue.Bool(true)))

    val rating: FeedbackRating = feedback.rating(target)
    rating.average      // Double: 0 only when there are no ratings
    rating.count        // Int?: when reported

    val reviews: List<Feedback> = feedback.feedback(target)   // reviews of one object
    val mine = feedback.myFeedback()                          // the user's own reviews
    val all = feedback.allFeedback()                          // every review visible to the caller

    feedback.updateFeedback(id = review.id, rating = 4)       // only non-null fields are sent
    feedback.updateFeedback(id = review.id, text = "Now open 24/7")
    feedback.deleteFeedback(id = review.id)
}

feedback.rating(target) { result -> result.onSuccess { show(it.average) } }   // callback form
```

- **Targets.** `FeedbackTarget(type, id)` pairs a `FeedbackObjectType` (`PLACE`, `ROUTE`, `STOP`,
  `TRIP`; wire values `FEEDBACK_OBJECT_TYPE_*`) with the object's id. For places, the id is
  `YPlace.id`.
- **Rating range.** A rating outside 1..5 is rejected by the backend with `422`.
- **Properties.** Free-form attributes stored with the review. JSON has no NaN or infinity, so a
  `JsonValue.Num` holding one throws `YarrowError.Unsupported` before the request is sent; a
  `JsonValue.Null` member is left out of the request. The web app saves `properties.name` (the
  place name) with each review and uses it to label "My reviews".
- **Average rating.** `rating.average` is `0` only when the object has no ratings (the backend
  answers `null`, `{}` or a zero count). A rating response the SDK cannot read, such as an unknown
  field name or a count without its average, throws `YarrowError.Decoding` rather than reporting
  `0`.
- **Return values** follow `SavedPlacesManager`'s rules: `submitFeedback` returns the new review
  (completed from the request when the backend echoes only the id, as in a bare `31` body) or `null`
  without an id; `updateFeedback` returns the review only when the response echoes it in full;
  `deleteFeedback` succeeds on any 2xx; the list calls throw `YarrowError.Decoding` for a list they
  cannot read.

### Models

| `Feedback` | Type | Notes |
|---|---|---|
| `id` | `Int` | Pass to `updateFeedback` / `deleteFeedback` |
| `objectType`, `objectId` | `FeedbackObjectType?`, `Int?` | Reviews from `feedback(target)` that omit them get them from the request |
| `target` | `FeedbackTarget?` | Computed, when both are known |
| `rating` | `Int` | 1..5; `0` when the backend omits it |
| `text` | `String?` | Blank text reads as `null` |
| `properties` | `Map<String, JsonValue>` | Attributes saved with the review |
| `author` | `FeedbackAuthor?` | Needs the author's id: `id`, `firstName`, `lastName`, `avatarUrl`, `displayName` |
| `authorName` | `String?` | "Ali Valiyev", also without an id; `null` -> show "Anonymous", as the web does |
| `authorId` | `Int?` | Compare with the signed-in user's id to find their own review |
| `authorAvatarUrl` | `String?` | Avatar paths (`/media/avatars/42.png`) resolve against `https://id.yarrow.uz`; `FeedbackAuthor.DEFAULT_AVATAR_URL` is the web's placeholder |
| `isAccepted` | `Boolean?` | `is_accepted`: `true` published, `false` pending review, `null` not sent |
| `isPublished` | `Boolean` | `isAccepted == true` |
| `createdAt`, `updatedAt` | `Instant?` | When the backend reports them |

- **Author.** The live backend sends the author flat (`user_id`, `user_first_name`,
  `user_last_name`, the fields the Yarrow web app's review mapper reads); a nested `user` object
  and plain `first_name` / `last_name` are read too.
- **Moderation.** Protobuf replies drop a `false`, and the web app shows a review without
  `is_accepted` as "Pending review". Do the same in a "My reviews" list with `!review.isPublished`;
  `isAccepted == false` would miss the reviews sent without the field.

`FeedbackRating` has `target` (echoed from the request), `average: Double` and `count: Int?`.

## See also

- [Map Editor](map-editor.md) - incident reports and map-edit suggestions (same token model)
- [Error Handling](error-handling.md) - `YarrowError` cases, `YarrowResult`, coroutine conventions
- [Search & Geocoding](search-and-geocoding.md) - where `YPlace.id` comes from
