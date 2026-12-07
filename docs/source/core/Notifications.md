# Notification topics and subscriptions

The sensiNact core publishes notifications as OSGi Typed Events. A component receives them by registering a `TypedEventHandler` service with an `EventTopics` property, or through a session listener (see the `notification` examples). This page describes the topics used and the wildcards that can be used to select them.

## Topic structure

A topic is a sequence of segments separated by `/`. The first segment identifies the type of notification. The remaining segments identify the model, the provider, the service and the resource concerned.

| Notification type | Topic | Payload type |
|-------------------|-------|--------------|
| Data change | `DATA/<model>/<provider>/<service>/<resource>` | `ResourceDataNotification` |
| Metadata change | `METADATA/<model>/<provider>/<service>/<resource>` | `ResourceMetaDataNotification` |
| Action call | `ACTION/<model>/<provider>/<service>/<resource>` | `ResourceActionNotification` |
| Lifecycle | `LIFECYCLE/<model>/<provider>[/<service>[/<resource>]]` | `LifecycleNotification` |
| Linked provider | `LINKED/<model>/<provider>` | `LinkedProviderNotification` |

Lifecycle notifications can be published at the provider, service or resource level, so the service and resource segments are optional. An example topic for each type:

* `DATA/sensorthings/weather-station/weather/temperature`
* `METADATA/sensorthings/weather-station/weather/temperature`
* `ACTION/sensorthings/weather-station/admin/reboot`
* `LIFECYCLE/sensorthings/weather-station/weather/temperature` (resource created or removed)
* `LINKED/sensorthings/weather-station`

## Wildcards

A topic filter, such as the value of `@EventTopics`, can contain two wildcards. They behave as defined by the OSGi Typed Events 1.1 specification.

| Wildcard | Meaning | Where it is allowed |
|----------|---------|---------------------|
| `+` | Matches exactly one whole segment. | In any position, any number of times. |
| `*` | Matches one or more trailing segments (multi-level). | Only as the last segment. |

Notes on the exact semantics:

* A wildcard must be a whole segment: a filter such as `DATA/temp+/x` is invalid, and the bus ignores it with a warning.
* The `+` wildcard never matches zero segments and never matches part of a segment.
* `a/*` does not match the topic `a` itself, only topics with at least one more segment.
* The `+` wildcard is always enabled. Earlier versions of sensiNact did not support it, and filters had to use `*` or an exact name.

Examples:

| Filter | Selects |
|--------|---------|
| `DATA/*` | All data notifications. |
| `DATA/+/+/+/temperature` | The data notifications of every resource named `temperature`, in any model, provider and service. |
| `DATA/sensorthings/weather-station/*` | All data notifications of one provider. |
| `DATA/+/weather-station/weather/+` | All resources of the `weather` service of the `weather-station` provider, in any model. |
| `LIFECYCLE/+/weather-station` | Provider-level lifecycle notifications only, as `+` matches a single segment. |
| `LIFECYCLE/+/weather-station/*` | Service and resource-level lifecycle notifications of the provider, but not provider-level ones. |
| `LINKED/+/+` | All linked provider notifications. |

## Escaping

A topic segment can only contain Java identifier characters and `-`. Model, provider, service and resource names that contain other characters (for example `.`, `:` or a space) are escaped by the core, using `$` followed by four hexadecimal digits for each character (`$` itself becomes `$0024`).

Use `TopicUtils` (package `org.eclipse.sensinact.core.notification`) when building a filter or interpreting a topic:

* `TopicUtils.escapeTopic(String)` escapes each segment of a topic and keeps the `/` separators.
* `TopicUtils.escapeTopicFilter(String)` does the same for a filter, leaving the wildcards untouched.
* `TopicUtils.escapeTopicPart(String, boolean)` escapes a single segment, optionally allowing wildcard characters.
* `TopicUtils.unescapeTopic(String)` and `TopicUtils.unescapeTopicFilter(String)` reverse the operation, for example to display the topic of a received event.

For example, a provider named `my.sensor` appears in the topic as `my$002esensor`, and the filter for its data is `DATA/+/` followed by `TopicUtils.escapeTopicPart("my.sensor", false)` followed by `/*`.
