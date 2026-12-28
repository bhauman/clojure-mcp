(ns clojure-mcp.modern-server
  "Serves MCP protocol revision 2026-07-28.

   That revision is stateless: there is no `initialize` handshake and every
   request names its protocol version in `_meta`. The Java SDK implements it in
   `io.modelcontextprotocol.modern`, which shares no types with the server for
   the earlier (\"legacy\") revisions, so ClojureMCP runs one server of each kind.

   Components are built once, as legacy specifications (see
   `clojure-mcp.core/create-async-tool` and friends), and adapted here."
  (:require [clojure.string :as string])
  (:import [io.modelcontextprotocol.json McpJsonMapper]
           [io.modelcontextprotocol.json.schema JsonSchemaValidator]
           [io.modelcontextprotocol.modern
            McpSchema$CacheScope
            McpSchema$CallToolResult
            McpSchema$GetPromptResult
            McpSchema$Implementation
            McpSchema$Prompt
            McpSchema$ReadResourceResult
            McpSchema$Resource
            McpSchema$Tool]
           [io.modelcontextprotocol.modern.server
            McpAsyncResponse
            McpServer]
           [io.modelcontextprotocol.modern.server.feature
            McpAsyncPrompt
            McpAsyncPrompt$Handler
            McpAsyncPromptRepository
            McpAsyncResource
            McpAsyncResource$Handler
            McpAsyncResourceRepository
            McpAsyncTool
            McpAsyncTool$Handler
            McpAsyncToolRepository
            McpChangeFeed
            PromptsFeature
            PromptsPage
            ResourcesFeature
            ResourcesPage
            ServerChange$PromptsListChanged
            ServerChange$ResourcesListChanged
            ServerChange$ToolsListChanged
            ToolsFeature
            ToolsPage]
           [io.modelcontextprotocol.server
            McpServerFeatures$AsyncPromptSpecification
            McpServerFeatures$AsyncResourceSpecification
            McpServerFeatures$AsyncToolSpecification]
           [io.modelcontextprotocol.spec
            McpSchema$CallToolRequest
            McpSchema$GetPromptRequest
            McpSchema$ReadResourceRequest]
           [java.util.function BiFunction Function]
           [reactor.core.publisher Mono]))

;; The two schemas are separate Java types with the same JSON shape, so values
;; cross between them through the JSON mapper.
(defn- convert [^McpJsonMapper json-mapper value ^Class target]
  (.convertValue json-mapper value target))

(defn- call-legacy-handler
  "Calls a legacy specification's `handler` with a modern request, returning a
   Mono of a modern response."
  ^Mono [json-mapper ^BiFunction handler ctx request request-class result-class]
  (-> ^Mono (.apply handler ctx (convert json-mapper request request-class))
      (.map (reify Function
              (apply [_ result]
                (McpAsyncResponse/result (convert json-mapper result result-class)))))))

(defn- adapt-tool [json-mapper ^McpServerFeatures$AsyncToolSpecification spec]
  (let [definition (convert json-mapper (.tool spec) McpSchema$Tool)
        handler (.callHandler spec)]
    {:id (.name (.tool spec))
     :definition definition
     :component (McpAsyncTool/of
                 definition
                 (reify McpAsyncTool$Handler
                   (call [_ ctx request]
                     (call-legacy-handler json-mapper handler ctx request
                                          McpSchema$CallToolRequest
                                          McpSchema$CallToolResult))))}))

(defn- adapt-prompt [json-mapper ^McpServerFeatures$AsyncPromptSpecification spec]
  (let [definition (convert json-mapper (.prompt spec) McpSchema$Prompt)
        handler (.promptHandler spec)]
    {:id (.name (.prompt spec))
     :definition definition
     :component (McpAsyncPrompt/of
                 definition
                 (reify McpAsyncPrompt$Handler
                   (get [_ ctx request]
                     (call-legacy-handler json-mapper handler ctx request
                                          McpSchema$GetPromptRequest
                                          McpSchema$GetPromptResult))))}))

(defn- adapt-resource [json-mapper ^McpServerFeatures$AsyncResourceSpecification spec]
  (let [handler (.readHandler spec)]
    {:id (.uri (.resource spec))
     :definition (convert json-mapper (.resource spec) McpSchema$Resource)
     :component (McpAsyncResource/of
                 (reify McpAsyncResource$Handler
                   (read [_ ctx request]
                     (call-legacy-handler json-mapper handler ctx request
                                          McpSchema$ReadResourceRequest
                                          McpSchema$ReadResourceResult))))}))

(defn- definitions [catalog kind]
  (mapv :definition (get @catalog kind)))

(defn- find-component ^Mono [catalog kind id]
  (Mono/justOrEmpty
   ^Object (some #(when (= id (:id %)) (:component %)) (get @catalog kind))))

(defn- tool-repository [catalog]
  (reify McpAsyncToolRepository
    (list [_ _ctx _cursor] (Mono/just (ToolsPage/of (definitions catalog :tools))))
    (find [_ _ctx tool-name] (find-component catalog :tools tool-name))))

(defn- prompt-repository [catalog]
  (reify McpAsyncPromptRepository
    (list [_ _ctx _cursor] (Mono/just (PromptsPage/of (definitions catalog :prompts))))
    (find [_ _ctx prompt-name] (find-component catalog :prompts prompt-name))))

(defn- resource-repository [catalog]
  (reify McpAsyncResourceRepository
    (list [_ _ctx _cursor] (Mono/just (ResourcesPage/of (definitions catalog :resources))))
    (find [_ _ctx uri] (find-component catalog :resources uri))))

(defn create
  "Creates a server for protocol revision 2026-07-28 with an empty catalog.

   Takes a map with:
    :server-name      - name reported to clients
    :server-version   - version reported to clients
    :instructions     - (optional) server instructions; nil or blank omits them
    :json-mapper      - the McpJsonMapper
    :schema-validator - the JsonSchemaValidator applied to tool arguments

   Returns a map to pass to `add-tool`, `add-prompt`, `add-resource` and
   `close`; its :server is the McpServer to hand to a transport."
  [{:keys [server-name server-version instructions json-mapper schema-validator]}]
  (let [catalog (atom {:tools [] :prompts [] :resources []})
        changes (McpChangeFeed.)
        builder (-> (McpServer/builder)
                    (.serverInfo (-> (McpSchema$Implementation/builder server-name server-version)
                                     (.build)))
                    (.jsonMapper json-mapper)
                    (.feature (ToolsFeature/ofAsync
                               ^McpAsyncToolRepository (tool-repository catalog)
                               ^McpJsonMapper json-mapper
                               ^JsonSchemaValidator schema-validator
                               0 McpSchema$CacheScope/PRIVATE))
                    (.feature (PromptsFeature/ofAsync
                               ^McpAsyncPromptRepository (prompt-repository catalog)
                               ^McpJsonMapper json-mapper
                               0 McpSchema$CacheScope/PRIVATE))
                    (.feature (ResourcesFeature/ofAsync
                               ^McpAsyncResourceRepository (resource-repository catalog)
                               ^McpJsonMapper json-mapper
                               0 McpSchema$CacheScope/PRIVATE))
                    (.subscriptions changes))]
    (when-not (string/blank? instructions)
      (.instructions builder instructions))
    {:server (.build builder)
     :catalog catalog
     :changes changes
     :json-mapper json-mapper}))

(defn- put-entry
  "Replaces the entry with the same :id in place, or appends a new one."
  [entries {:keys [id] :as entry}]
  (if (some #(= id (:id %)) entries)
    (mapv #(if (= id (:id %)) entry %) entries)
    (conj entries entry)))

(defn- add-entry! [{:keys [catalog ^McpChangeFeed changes]} kind entry change]
  (swap! catalog update kind put-entry entry)
  (.broadcast changes change))

(defn add-tool
  "Adds a legacy AsyncToolSpecification, replacing any tool of the same name."
  [{:keys [json-mapper] :as modern} spec]
  (add-entry! modern :tools (adapt-tool json-mapper spec) (ServerChange$ToolsListChanged.)))

(defn add-prompt
  "Adds a legacy AsyncPromptSpecification, replacing any prompt of the same name."
  [{:keys [json-mapper] :as modern} spec]
  (add-entry! modern :prompts (adapt-prompt json-mapper spec) (ServerChange$PromptsListChanged.)))

(defn add-resource
  "Adds a legacy AsyncResourceSpecification, replacing any resource with the same URI."
  [{:keys [json-mapper] :as modern} spec]
  (add-entry! modern :resources (adapt-resource json-mapper spec) (ServerChange$ResourcesListChanged.)))

(defn close
  "Ends open `subscriptions/listen` streams."
  [{:keys [^McpServer server]}]
  (.closeGracefully server))
