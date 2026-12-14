CREATE TABLE "sync_accounts" (
	"id" text PRIMARY KEY NOT NULL,
	"handle_hash" text NOT NULL,
	"verifier" text NOT NULL,
	"owner" boolean DEFAULT false NOT NULL,
	"lineage_id" text NOT NULL,
	"key_version" integer NOT NULL,
	"seq" bigint DEFAULT 0 NOT NULL,
	"head" "bytea",
	"bytes" integer DEFAULT 0 NOT NULL,
	"created_at" timestamp with time zone NOT NULL,
	"last_pulled" timestamp with time zone NOT NULL,
	CONSTRAINT "sync_accounts_handle_hash_unique" UNIQUE("handle_hash")
);
--> statement-breakpoint
CREATE TABLE "sync_devices" (
	"id" text PRIMARY KEY NOT NULL,
	"account_id" text NOT NULL,
	"token_hash" text NOT NULL,
	"nonce_hash" text,
	"pulled_to" bigint DEFAULT 0 NOT NULL,
	"created_at" timestamp with time zone NOT NULL,
	"last_pulled" timestamp with time zone NOT NULL,
	CONSTRAINT "sync_devices_token_hash_unique" UNIQUE("token_hash")
);
--> statement-breakpoint
CREATE TABLE "sync_items" (
	"account_id" text NOT NULL,
	"item_id" "bytea" NOT NULL,
	"kind_code" smallint NOT NULL,
	"key_version" integer NOT NULL,
	"seq" bigint NOT NULL,
	"device_id" text,
	"blob" "bytea" NOT NULL,
	"updated_at" timestamp with time zone NOT NULL,
	CONSTRAINT "sync_items_account_id_item_id_pk" PRIMARY KEY("account_id","item_id")
);
--> statement-breakpoint
CREATE TABLE "sync_passes" (
	"pass_hash" text PRIMARY KEY NOT NULL,
	"account_id" text,
	"created_at" timestamp with time zone NOT NULL,
	"expires_at" timestamp with time zone NOT NULL,
	"used_at" timestamp with time zone,
	"lineage_id" text
);
--> statement-breakpoint
CREATE TABLE "sync_reset_events" (
	"id" bigserial PRIMARY KEY NOT NULL,
	"lineage_id" text NOT NULL,
	"address_hash" text NOT NULL,
	"at" timestamp with time zone NOT NULL
);
--> statement-breakpoint
CREATE TABLE "sync_resets" (
	"hash" text PRIMARY KEY NOT NULL,
	"what" text NOT NULL,
	"reset_at" timestamp with time zone NOT NULL,
	CONSTRAINT "sync_resets_what_check" CHECK ("sync_resets"."what" in ('handle', 'token'))
);
--> statement-breakpoint
ALTER TABLE "sync_devices" ADD CONSTRAINT "sync_devices_account_id_sync_accounts_id_fk" FOREIGN KEY ("account_id") REFERENCES "public"."sync_accounts"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "sync_items" ADD CONSTRAINT "sync_items_account_id_sync_accounts_id_fk" FOREIGN KEY ("account_id") REFERENCES "public"."sync_accounts"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
CREATE UNIQUE INDEX "sync_accounts_owner_idx" ON "sync_accounts" USING btree ("owner") WHERE "sync_accounts"."owner";--> statement-breakpoint
CREATE INDEX "sync_devices_account_idx" ON "sync_devices" USING btree ("account_id");--> statement-breakpoint
CREATE INDEX "sync_devices_last_pulled_idx" ON "sync_devices" USING btree ("last_pulled");--> statement-breakpoint
CREATE INDEX "sync_items_seq_idx" ON "sync_items" USING btree ("account_id","seq");--> statement-breakpoint
CREATE INDEX "sync_reset_events_lineage_idx" ON "sync_reset_events" USING btree ("lineage_id","at");--> statement-breakpoint
CREATE INDEX "sync_reset_events_address_idx" ON "sync_reset_events" USING btree ("address_hash","at");--> statement-breakpoint
CREATE INDEX "sync_resets_reset_at_idx" ON "sync_resets" USING btree ("reset_at");