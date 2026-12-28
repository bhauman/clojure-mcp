(ns clojure-mcp.stdio-router
  "Splits one stdio connection between two MCP servers: one for protocol
   revision 2026-07-28 (\"modern\") and one for the earlier revisions (\"legacy\").

   Each server gets its own pair of streams. A message goes to the legacy server
   when the client has opened with `initialize` and the message doesn't name a
   protocol version in `_meta`; everything else goes to the modern server."
  (:require [taoensso.timbre :as log])
  (:import [io.modelcontextprotocol.json McpJsonMapper]
           [io.modelcontextprotocol.modern
            JsonRpc
            JsonRpc$JSONRPCNotification
            JsonRpc$JSONRPCRequest
            McpSchema$MetaKeys
            McpStdio]
           [io.modelcontextprotocol.spec McpSchema]
           [java.io
            BufferedReader
            ByteArrayOutputStream
            IOException
            InputStream
            InputStreamReader
            OutputStream
            PipedInputStream
            PipedOutputStream]
           [java.nio.charset StandardCharsets]
           [java.util Map]))

(def ^:private pipe-size (* 64 1024))

(def max-message-size
  "In characters. The SDK drops longer messages without an answer, which leaves
   the client waiting, and its default of 16M is within reach of a file write."
  Integer/MAX_VALUE)

(defn- names-protocol-version? [params]
  (and (instance? Map params)
       (let [meta-map (.get ^Map params "_meta")]
         (and (instance? Map meta-map)
              (some? (.get ^Map meta-map McpSchema$MetaKeys/PROTOCOL_VERSION))))))

(defn- legacy-message?
  "Whether the legacy server can parse `line`. It shuts down on one it can't."
  [json-mapper line]
  (try
    (some? (McpSchema/deserializeJsonRpcMessage json-mapper line))
    (catch Exception _ false)))

(defn- classify
  "Returns :modern or :initialize for a message that decides its own
   era, :unspecified for one that follows the connection's, or :malformed."
  [json-mapper line]
  (try
    (let [message (JsonRpc/deserializeMessage json-mapper line)
          request? (instance? JsonRpc$JSONRPCRequest message)
          params (cond
                   request? (.params ^JsonRpc$JSONRPCRequest message)
                   (instance? JsonRpc$JSONRPCNotification message)
                   (.params ^JsonRpc$JSONRPCNotification message))]
      (cond
        (names-protocol-version? params) :modern
        (and request? (= "initialize" (.method ^JsonRpc$JSONRPCRequest message))) :initialize
        :else :unspecified))
    (catch Exception _ :malformed)))

(defn- message-output
  "An OutputStream that buffers until flushed, then writes to `out` in one piece
   so that the two servers' messages never interleave. Discards its content
   while `open?` returns false."
  ^OutputStream [^OutputStream out open?]
  (proxy [ByteArrayOutputStream] []
    (flush []
      (let [^ByteArrayOutputStream this this]
        (when (open?)
          (locking out
            (.writeTo this out)
            (.flush out)))
        (.reset this)))))

(defn create
  "Creates a router over the InputStream `in` and OutputStream `out`.

   Returns a map with the streams for each server, {:in ... :out ...} under
   :legacy and :modern. Nothing is read from `in` until `start`."
  [{:keys [^InputStream in ^OutputStream out ^McpJsonMapper json-mapper]}]
  (let [legacy-in (PipedInputStream. (int pipe-size))
        modern-in (PipedInputStream. (int pipe-size))
        ;; The legacy server announces list changes to any client as components
        ;; are registered. A 2026-07-28 client must not see those, so nothing it
        ;; writes goes out before the client has sent `initialize`.
        legacy? (atom false)]
    {:in in
     :json-mapper json-mapper
     :legacy? legacy?
     :stopped? (atom false)
     :legacy {:in legacy-in :out (message-output out #(deref legacy?))}
     :modern {:in modern-in :out (message-output out (constantly true))}
     :legacy-sink (PipedOutputStream. legacy-in)
     :modern-sink (PipedOutputStream. modern-in)}))

(defn- forward [^PipedOutputStream sink ^String line]
  (.write sink (.getBytes (str line "\n") StandardCharsets/UTF_8))
  (.flush sink))

(defn stop
  "Ends the input of both servers, which shuts them down. The routing thread may
   stay blocked reading `in`; it discards the next message and ends."
  [{:keys [stopped? ^PipedOutputStream legacy-sink ^PipedOutputStream modern-sink]}]
  (reset! stopped? true)
  (.close legacy-sink)
  (.close modern-sink))

(defn- route-lines
  [{:keys [^InputStream in json-mapper legacy? stopped? legacy-sink modern-sink] :as router}]
  (try
    (let [reader (BufferedReader. (InputStreamReader. in StandardCharsets/UTF_8))]
      (loop []
        (when-let [line (when-not @stopped?
                          (McpStdio/readLine reader max-message-size))]
          (when-not (or @stopped? (.isBlank ^String line))
            (let [kind (classify json-mapper line)]
              (when (= :initialize kind)
                (reset! legacy? true))
              ;; Malformed input also goes to the modern server, which answers
              ;; a bad request with a JSON-RPC error and carries on.
              (forward (if (and (or (= :initialize kind)
                                    (and (= :unspecified kind) @legacy?))
                                (legacy-message? json-mapper line))
                         legacy-sink
                         modern-sink)
                       line)))
          (recur))))
    (catch IOException e
      ;; Reading failed, or one of the servers has shut down. Don't keep a
      ;; connection open that nobody answers.
      (when-not @stopped?
        (log/warn e "The MCP connection failed")))
    (finally
      (stop router))))

(defn start
  "Starts routing on a new thread. It is a daemon thread, because a read of
   System/in can't be interrupted: the legacy server's reader is what keeps the
   JVM alive, until its input ends."
  [router]
  (doto (Thread. ^Runnable #(route-lines router) "mcp-stdio-router")
    (.setDaemon true)
    (.start))
  nil)
