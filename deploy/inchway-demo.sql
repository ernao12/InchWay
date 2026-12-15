--
-- PostgreSQL database dump
--

-- Dumped from database version 17.5 (Debian 17.5-1.pgdg110+1)
-- Dumped by pg_dump version 17.5 (Debian 17.5-1.pgdg110+1)

SET statement_timeout = 0;
SET lock_timeout = 0;
SET idle_in_transaction_session_timeout = 0;
SET transaction_timeout = 0;
SET client_encoding = 'UTF8';
SET standard_conforming_strings = on;
SELECT pg_catalog.set_config('search_path', '', false);
SET check_function_bodies = false;
SET xmloption = content;
SET client_min_messages = warning;
SET row_security = off;

--
-- Name: postgis; Type: EXTENSION; Schema: -; Owner: -
--

CREATE EXTENSION IF NOT EXISTS postgis WITH SCHEMA public;


--
-- Name: EXTENSION postgis; Type: COMMENT; Schema: -; Owner: -
--

COMMENT ON EXTENSION postgis IS 'PostGIS geometry and geography spatial types and functions';


--
-- Name: pgrouting; Type: EXTENSION; Schema: -; Owner: -
--

CREATE EXTENSION IF NOT EXISTS pgrouting WITH SCHEMA public;


--
-- Name: EXTENSION pgrouting; Type: COMMENT; Schema: -; Owner: -
--

COMMENT ON EXTENSION pgrouting IS 'pgRouting Extension';


--
-- Name: fn_credibility(double precision, timestamp with time zone, character varying, double precision, double precision, timestamp with time zone, timestamp with time zone, double precision); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.fn_credibility(log_odds double precision, log_odds_at timestamp with time zone, status character varying, prior double precision, half_life_hours double precision, expected_end_at timestamp with time zone, at_time timestamp with time zone, half_life_after_end_hours double precision DEFAULT 24) RETURNS double precision
    LANGUAGE sql IMMUTABLE PARALLEL SAFE
    AS $$
  SELECT 1.0 / (1.0 + exp(-fn_log_odds_at(log_odds, log_odds_at, status, prior, half_life_hours,
                                         expected_end_at, at_time, half_life_after_end_hours)))
$$;


--
-- Name: fn_edge_extra_m(text, boolean); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.fn_edge_extra_m(edge_type text, signal boolean) RETURNS double precision
    LANGUAGE sql IMMUTABLE
    AS $$
  SELECT CASE WHEN edge_type = 'ELEVATOR' THEN 40
              WHEN edge_type = 'CROSSING' AND signal IS TRUE THEN 30
              ELSE 0 END
$$;


SET default_tablespace = '';

SET default_table_access_method = heap;

--
-- Name: ped_edge; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.ped_edge (
    id bigint NOT NULL,
    source bigint NOT NULL,
    target bigint NOT NULL,
    edge_type character varying(16) NOT NULL,
    length_m double precision NOT NULL,
    slope_pct double precision DEFAULT 0,
    width_m double precision,
    surface character varying(16),
    tactile boolean DEFAULT false,
    kerb_height_cm double precision,
    signal boolean,
    audible_signal boolean,
    geom public.geometry(LineString,4326) NOT NULL,
    updated_at timestamp with time zone DEFAULT now(),
    zone character varying(16),
    origin character varying(16),
    CONSTRAINT ped_edge_edge_type_check CHECK (((edge_type)::text = ANY ((ARRAY['SIDEWALK'::character varying, 'CROSSING'::character varying, 'CURB_RAMP'::character varying, 'RAMP'::character varying, 'STAIRS'::character varying, 'ELEVATOR'::character varying, 'ESCALATOR'::character varying, 'FOOTWAY'::character varying])::text[]))),
    CONSTRAINT ped_edge_length_m_check CHECK ((length_m >= (0)::double precision)),
    CONSTRAINT ped_edge_origin_check CHECK (((origin)::text = ANY ((ARRAY['OSM'::character varying, 'GAP'::character varying, 'STATION'::character varying, 'MANUAL'::character varying])::text[])))
);


--
-- Name: fn_edge_factor(public.ped_edge, text, integer); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.fn_edge_factor(e public.ped_edge, profile text, dir integer) RETURNS double precision
    LANGUAGE sql STABLE
    AS $$
  SELECT fn_edge_factor(e.edge_type, e.slope_pct, e.width_m, e.surface, e.tactile, e.kerb_height_cm,
                        e.signal, e.audible_signal, profile, dir)
$$;


--
-- Name: fn_edge_factor(text, double precision, double precision, text, boolean, double precision, boolean, boolean, text, integer); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.fn_edge_factor(edge_type text, slope_pct double precision, width_m double precision, surface text, tactile boolean, kerb_height_cm double precision, signal boolean, audible_signal boolean, profile text, dir integer) RETURNS double precision
    LANGUAGE plpgsql IMMUTABLE
    AS $$
DECLARE
  wc BOOLEAN := profile IN ('WC_M', 'WC_E');
  f  DOUBLE PRECISION := 1;
  k  DOUBLE PRECISION;
BEGIN
  IF edge_type = 'STAIRS' THEN
    IF wc THEN RETURN -1; END IF;
    f := f * CASE profile WHEN 'STR' THEN 4 WHEN 'LUG' THEN 3 WHEN 'VI' THEN 1.2 WHEN 'ELD' THEN 2.5 ELSE 1 END;
  ELSIF edge_type = 'ESCALATOR' THEN
    IF dir < 0 OR wc OR profile = 'STR' THEN RETURN -1; END IF;
    f := f * 1.5;
  ELSIF edge_type = 'CROSSING' THEN
    IF signal IS TRUE THEN
      IF profile = 'VI' AND audible_signal IS NOT TRUE THEN f := f * 2; END IF;
    ELSE
      f := f * CASE WHEN wc OR profile = 'STR' THEN 1.5 WHEN profile = 'LUG' THEN 1.2
                    WHEN profile = 'VI' THEN 3 WHEN profile = 'ELD' THEN 2 ELSE 1 END;
    END IF;
  END IF;

  -- 台阶、电梯、扶梯是竖向连接，不再按坡度算
  IF edge_type NOT IN ('STAIRS', 'ELEVATOR', 'ESCALATOR') THEN
    k := fn_slope_factor(profile, coalesce(slope_pct, 0) * dir);
    IF k < 0 THEN RETURN -1; END IF;
    f := f * k;
  END IF;

  IF width_m IS NOT NULL AND width_m < 0.9 THEN
    IF wc THEN RETURN -1; END IF;
    f := f * CASE profile WHEN 'STR' THEN 2 WHEN 'LUG' THEN 1.5 ELSE 1 END;
  END IF;

  IF kerb_height_cm IS NOT NULL AND kerb_height_cm > 3 THEN
    IF wc THEN RETURN -1; END IF;
    f := f * CASE WHEN profile IN ('STR', 'LUG', 'ELD') THEN 1.5 ELSE 1 END;
  ELSIF kerb_height_cm IS NOT NULL AND kerb_height_cm >= 1 THEN
    f := f * CASE profile WHEN 'WC_M' THEN 2 WHEN 'WC_E' THEN 1.5 WHEN 'VI' THEN 1 ELSE 1.2 END;
  END IF;

  IF surface IN ('GRAVEL', 'GRASS') THEN
    f := f * CASE WHEN wc THEN 3 WHEN profile = 'VI' THEN 1.5 ELSE 2 END;
  END IF;

  IF profile = 'VI' AND tactile IS TRUE THEN
    f := f * 0.8;
  END IF;
  RETURN f;
END
$$;


--
-- Name: fn_log_odds_at(double precision, timestamp with time zone, character varying, double precision, double precision, timestamp with time zone, timestamp with time zone, double precision); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.fn_log_odds_at(log_odds double precision, log_odds_at timestamp with time zone, status character varying, prior double precision, half_life_hours double precision, expected_end_at timestamp with time zone, at_time timestamp with time zone, half_life_after_end_hours double precision DEFAULT 24) RETURNS double precision
    LANGUAGE sql IMMUTABLE PARALLEL SAFE
    AS $$
  SELECT CASE
    -- 已结束的事件冻结在结束时的值
    WHEN status NOT IN ('PENDING', 'ACTIVE') THEN log_odds
    -- 有期限：到期前不衰减，到期后按 T½_end 衰减
    WHEN expected_end_at IS NOT NULL THEN
      CASE
        WHEN at_time <= GREATEST(log_odds_at, expected_end_at) THEN log_odds
        ELSE ln(prior / (1 - prior)) + (log_odds - ln(prior / (1 - prior)))
             * power(2.0::DOUBLE PRECISION,
                     -(EXTRACT(EPOCH FROM (at_time - GREATEST(log_odds_at, expected_end_at)))::DOUBLE PRECISION
                       / 3600.0 / half_life_after_end_hours))
      END
    -- 永久类型不衰减
    WHEN half_life_hours IS NULL THEN log_odds
    WHEN at_time <= log_odds_at THEN log_odds
    ELSE ln(prior / (1 - prior)) + (log_odds - ln(prior / (1 - prior)))
         * power(2.0::DOUBLE PRECISION,
                 -(EXTRACT(EPOCH FROM (at_time - log_odds_at))::DOUBLE PRECISION / 3600.0 / half_life_hours))
  END
$$;


--
-- Name: fn_slope_factor(text, double precision); Type: FUNCTION; Schema: public; Owner: -
--

CREATE FUNCTION public.fn_slope_factor(profile text, s double precision) RETURNS double precision
    LANGUAGE sql IMMUTABLE
    AS $$
  SELECT CASE profile
    WHEN 'WC_M' THEN CASE
      WHEN abs(s) <= 5 THEN 1
      WHEN abs(s) <= 8.33 THEN CASE WHEN s > 0 THEN 1.5 ELSE 1.2 END
      WHEN abs(s) <= 12.5 THEN CASE WHEN s > 0 THEN 3 ELSE 2 END
      ELSE -1 END
    WHEN 'WC_E' THEN CASE
      WHEN abs(s) <= 8.33 THEN 1
      WHEN abs(s) <= 12.5 THEN 1.5
      WHEN abs(s) <= 16.67 THEN 3
      ELSE -1 END
    WHEN 'ELD' THEN CASE
      WHEN abs(s) <= 5 THEN 1 WHEN abs(s) <= 8.33 THEN 1.2 WHEN abs(s) <= 12.5 THEN 1.5 ELSE 2 END
    WHEN 'VI' THEN CASE
      WHEN abs(s) <= 8.33 THEN 1 WHEN abs(s) <= 12.5 THEN 1.1 ELSE 1.2 END
    ELSE CASE  -- STR 婴儿车、LUG 拉杆箱
      WHEN abs(s) <= 5 THEN 1 WHEN abs(s) <= 8.33 THEN 1.1 WHEN abs(s) <= 12.5 THEN 1.3 ELSE 1.6 END
  END
$$;


--
-- Name: audit_log; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.audit_log (
    id bigint NOT NULL,
    operator_id bigint NOT NULL,
    action character varying(32) NOT NULL,
    target_type character varying(16) NOT NULL,
    target_id bigint NOT NULL,
    ip character varying(45),
    created_at timestamp with time zone NOT NULL
);


--
-- Name: audit_log_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.audit_log_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: audit_log_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.audit_log_id_seq OWNED BY public.audit_log.id;


--
-- Name: edge_penalty; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.edge_penalty (
    edge_id bigint NOT NULL,
    profile character varying(8) NOT NULL,
    factor double precision DEFAULT 1 NOT NULL,
    blocked boolean DEFAULT false NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    note character varying(200),
    CONSTRAINT edge_penalty_factor_check CHECK ((factor >= (1)::double precision)),
    CONSTRAINT edge_penalty_profile_check CHECK (((profile)::text = ANY ((ARRAY['WC_M'::character varying, 'WC_E'::character varying, 'STR'::character varying, 'LUG'::character varying, 'VI'::character varying, 'ELD'::character varying])::text[])))
);


--
-- Name: flyway_schema_history; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.flyway_schema_history (
    installed_rank integer NOT NULL,
    version character varying(50),
    description character varying(200) NOT NULL,
    type character varying(20) NOT NULL,
    script character varying(1000) NOT NULL,
    checksum integer,
    installed_by character varying(100) NOT NULL,
    installed_on timestamp without time zone DEFAULT now() NOT NULL,
    execution_time integer NOT NULL,
    success boolean NOT NULL
);


--
-- Name: help_request; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.help_request (
    id bigint NOT NULL,
    requester_id bigint NOT NULL,
    status character varying(16) NOT NULL,
    need_type character varying(16) NOT NULL,
    note character varying(200),
    geom public.geometry(Point,4326) NOT NULL,
    radius_m integer NOT NULL,
    volunteer_id bigint,
    idempotency_key character varying(64),
    broadcast_at timestamp with time zone NOT NULL,
    created_at timestamp with time zone NOT NULL,
    matched_at timestamp with time zone,
    arrived_at timestamp with time zone,
    finished_at timestamp with time zone,
    cancelled_by character varying(16),
    version integer DEFAULT 0 NOT NULL,
    note_enc text,
    coarsened_at timestamp with time zone,
    anonymized_at timestamp with time zone,
    CONSTRAINT help_request_cancelled_by_check CHECK (((cancelled_by)::text = ANY ((ARRAY['REQUESTER'::character varying, 'VOLUNTEER'::character varying])::text[]))),
    CONSTRAINT help_request_need_type_check CHECK (((need_type)::text = ANY ((ARRAY['GUIDE_CROSSING'::character varying, 'FIND_ENTRANCE'::character varying, 'CARRY'::character varying, 'OTHER'::character varying])::text[]))),
    CONSTRAINT help_request_radius_m_check CHECK ((radius_m > 0)),
    CONSTRAINT help_request_status_check CHECK (((status)::text = ANY ((ARRAY['BROADCASTING'::character varying, 'MATCHED'::character varying, 'IN_SERVICE'::character varying, 'FINISHED'::character varying, 'CANCELLED'::character varying, 'ESCALATED'::character varying])::text[])))
);


--
-- Name: help_request_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.help_request_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: help_request_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.help_request_id_seq OWNED BY public.help_request.id;


--
-- Name: metro_entrance; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.metro_entrance (
    id bigint NOT NULL,
    station_name character varying(64) NOT NULL,
    entrance_code character varying(16) NOT NULL,
    node_id bigint NOT NULL,
    has_elevator boolean DEFAULT false NOT NULL,
    escalator character varying(8) DEFAULT 'NONE'::character varying NOT NULL,
    has_ramp boolean DEFAULT false NOT NULL,
    source character varying(16) NOT NULL,
    verified_at timestamp with time zone,
    CONSTRAINT metro_entrance_escalator_check CHECK (((escalator)::text = ANY ((ARRAY['UP'::character varying, 'DOWN'::character varying, 'BOTH'::character varying, 'NONE'::character varying])::text[]))),
    CONSTRAINT metro_entrance_source_check CHECK (((source)::text = ANY ((ARRAY['OSM'::character varying, 'OFFICIAL'::character varying, 'MANUAL'::character varying])::text[])))
);


--
-- Name: metro_entrance_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.metro_entrance_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: metro_entrance_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.metro_entrance_id_seq OWNED BY public.metro_entrance.id;


--
-- Name: obstacle_event; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.obstacle_event (
    id bigint NOT NULL,
    type_code character varying(8) NOT NULL,
    severity smallint NOT NULL,
    status character varying(16) NOT NULL,
    geom public.geometry(Point,4326) NOT NULL,
    pos_sigma_m double precision,
    edge_id bigint,
    edge_fraction double precision,
    log_odds double precision NOT NULL,
    log_odds_at timestamp with time zone NOT NULL,
    next_transition_at timestamp with time zone,
    evidence_count integer DEFAULT 0 NOT NULL,
    reporter_count integer DEFAULT 0 NOT NULL,
    previous_event_id bigint,
    recurrence_count integer DEFAULT 0 NOT NULL,
    expected_end_at timestamp with time zone,
    first_seen_at timestamp with time zone NOT NULL,
    last_evidence_at timestamp with time zone NOT NULL,
    version integer DEFAULT 0 NOT NULL,
    CONSTRAINT obstacle_event_edge_fraction_check CHECK (((edge_fraction >= (0)::double precision) AND (edge_fraction <= (1)::double precision))),
    CONSTRAINT obstacle_event_severity_check CHECK (((severity >= 1) AND (severity <= 5))),
    CONSTRAINT obstacle_event_status_check CHECK (((status)::text = ANY ((ARRAY['PENDING'::character varying, 'ACTIVE'::character varying, 'EXPIRED'::character varying, 'REJECTED'::character varying, 'RESOLVED'::character varying])::text[])))
);


--
-- Name: obstacle_event_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.obstacle_event_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: obstacle_event_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.obstacle_event_id_seq OWNED BY public.obstacle_event.id;


--
-- Name: obstacle_event_status_log; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.obstacle_event_status_log (
    id bigint NOT NULL,
    event_id bigint NOT NULL,
    from_status character varying(16),
    to_status character varying(16) NOT NULL,
    created_at timestamp with time zone NOT NULL
);


--
-- Name: obstacle_event_status_log_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.obstacle_event_status_log_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: obstacle_event_status_log_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.obstacle_event_status_log_id_seq OWNED BY public.obstacle_event_status_log.id;


--
-- Name: obstacle_evidence; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.obstacle_evidence (
    id bigint NOT NULL,
    event_id bigint NOT NULL,
    kind character varying(16) NOT NULL,
    user_id bigint,
    report_id bigint,
    reliability double precision,
    ai_prob double precision,
    weight double precision,
    delta_log_odds double precision NOT NULL,
    log_odds_after double precision NOT NULL,
    status_after character varying(16) NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT obstacle_evidence_kind_check CHECK (((kind)::text = ANY ((ARRAY['REPORT'::character varying, 'CONFIRM'::character varying, 'DENY'::character varying, 'REVIEW_APPROVE'::character varying, 'REVIEW_REJECT'::character varying, 'ORDER_RESOLVED'::character varying])::text[])))
);


--
-- Name: obstacle_evidence_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.obstacle_evidence_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: obstacle_evidence_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.obstacle_evidence_id_seq OWNED BY public.obstacle_evidence.id;


--
-- Name: obstacle_report; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.obstacle_report (
    id bigint NOT NULL,
    user_id bigint NOT NULL,
    status character varying(16) NOT NULL,
    geom public.geometry(Point,4326) NOT NULL,
    accuracy_m double precision,
    heading_deg double precision,
    loc_source character varying(16),
    ai_result jsonb,
    ai_model character varying(64),
    ai_prompt_ver character varying(16),
    ai_prob double precision,
    user_type_code character varying(8),
    user_severity smallint,
    slope_measured_pct double precision,
    reported_end_at date,
    event_id bigint,
    idempotency_key character varying(64),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    ai_done_at timestamp with time zone,
    submitted_at timestamp with time zone,
    CONSTRAINT obstacle_report_status_check CHECK (((status)::text = ANY ((ARRAY['AI_PENDING'::character varying, 'AI_DONE'::character varying, 'AI_FAILED'::character varying, 'IN_REVIEW'::character varying, 'SUBMITTED'::character varying, 'MERGED'::character varying, 'REJECTED'::character varying])::text[]))),
    CONSTRAINT obstacle_report_user_severity_check CHECK (((user_severity >= 1) AND (user_severity <= 5)))
);


--
-- Name: obstacle_report_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.obstacle_report_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: obstacle_report_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.obstacle_report_id_seq OWNED BY public.obstacle_report.id;


--
-- Name: obstacle_type; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.obstacle_type (
    code character varying(8) NOT NULL,
    category character(1) NOT NULL,
    name character varying(64) NOT NULL,
    example character varying(128),
    default_severity smallint NOT NULL,
    half_life_hours double precision,
    prior double precision DEFAULT 0.3 NOT NULL,
    affects_routing boolean DEFAULT true NOT NULL,
    profile_effect jsonb NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    sla_hours double precision,
    CONSTRAINT obstacle_type_category_check CHECK ((category = ANY (ARRAY['A'::bpchar, 'B'::bpchar, 'C'::bpchar, 'D'::bpchar, 'E'::bpchar]))),
    CONSTRAINT obstacle_type_default_severity_check CHECK (((default_severity >= 1) AND (default_severity <= 5))),
    CONSTRAINT obstacle_type_half_life_hours_check CHECK ((half_life_hours > (0)::double precision)),
    CONSTRAINT obstacle_type_prior_check CHECK (((prior > (0)::double precision) AND (prior < (1)::double precision))),
    CONSTRAINT obstacle_type_sla_hours_check CHECK ((sla_hours > (0)::double precision))
);


--
-- Name: ped_edge_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.ped_edge_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: ped_edge_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.ped_edge_id_seq OWNED BY public.ped_edge.id;


--
-- Name: ped_node; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.ped_node (
    id bigint NOT NULL,
    node_type character varying(16) DEFAULT 'JUNCTION'::character varying NOT NULL,
    geom public.geometry(Point,4326) NOT NULL,
    zone character varying(16)
);


--
-- Name: ped_node_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.ped_node_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: ped_node_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.ped_node_id_seq OWNED BY public.ped_node.id;


--
-- Name: pilot_zone; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.pilot_zone (
    code character varying(16) NOT NULL,
    name character varying(32) NOT NULL,
    geom public.geometry(Polygon,4326) NOT NULL
);


--
-- Name: report_media; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.report_media (
    id bigint NOT NULL,
    report_id bigint NOT NULL,
    object_key_raw character varying(256) NOT NULL,
    object_key_public character varying(256),
    phash bigint,
    width integer,
    height integer,
    created_at timestamp with time zone DEFAULT now() NOT NULL
);


--
-- Name: report_media_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.report_media_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: report_media_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.report_media_id_seq OWNED BY public.report_media.id;


--
-- Name: review_task; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.review_task (
    id bigint NOT NULL,
    target_type character varying(8) NOT NULL,
    report_id bigint NOT NULL,
    event_id bigint,
    reasons text[] NOT NULL,
    status character varying(8) DEFAULT 'OPEN'::character varying NOT NULL,
    assignee bigint,
    decision character varying(8),
    decided_type character varying(8),
    decided_severity smallint,
    decided_by bigint,
    decided_at timestamp with time zone,
    note character varying(200),
    created_at timestamp with time zone NOT NULL,
    CONSTRAINT review_task_decided_severity_check CHECK (((decided_severity >= 1) AND (decided_severity <= 5))),
    CONSTRAINT review_task_decision_check CHECK (((decision)::text = ANY ((ARRAY['APPROVE'::character varying, 'REJECT'::character varying, 'MERGE'::character varying])::text[]))),
    CONSTRAINT review_task_status_check CHECK (((status)::text = ANY ((ARRAY['OPEN'::character varying, 'DONE'::character varying])::text[]))),
    CONSTRAINT review_task_target_type_check CHECK (((target_type)::text = ANY ((ARRAY['REPORT'::character varying, 'EVENT'::character varying])::text[])))
);


--
-- Name: review_task_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.review_task_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: review_task_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.review_task_id_seq OWNED BY public.review_task.id;


--
-- Name: route_detour; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.route_detour (
    id bigint NOT NULL,
    event_id bigint NOT NULL,
    profile character varying(8) NOT NULL,
    created_at timestamp with time zone NOT NULL
);


--
-- Name: route_detour_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.route_detour_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: route_detour_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.route_detour_id_seq OWNED BY public.route_detour.id;


--
-- Name: sys_org; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.sys_org (
    id bigint NOT NULL,
    name character varying(64) NOT NULL,
    org_type character varying(16) NOT NULL,
    service_area public.geometry(MultiPolygon,4326),
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT sys_org_org_type_check CHECK (((org_type)::text = ANY ((ARRAY['MUNICIPAL'::character varying, 'PROPERTY'::character varying, 'METRO'::character varying, 'BIKE_SHARING'::character varying, 'NGO'::character varying, 'PLATFORM'::character varying])::text[])))
);


--
-- Name: sys_org_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.sys_org_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: sys_org_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.sys_org_id_seq OWNED BY public.sys_org.id;


--
-- Name: sys_user; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.sys_user (
    id bigint NOT NULL,
    username character varying(32) NOT NULL,
    password_hash character varying(100),
    display_name character varying(32) NOT NULL,
    role character varying(16) NOT NULL,
    org_id bigint,
    wx_openid character varying(64),
    status character varying(16) DEFAULT 'ACTIVE'::character varying NOT NULL,
    created_at timestamp with time zone DEFAULT now() NOT NULL,
    last_login_at timestamp with time zone,
    CONSTRAINT sys_user_check CHECK ((((role)::text <> 'ORG_HANDLER'::text) OR (org_id IS NOT NULL))),
    CONSTRAINT sys_user_role_check CHECK (((role)::text = ANY ((ARRAY['SUPER_ADMIN'::character varying, 'OPERATOR'::character varying, 'REVIEWER'::character varying, 'ORG_HANDLER'::character varying, 'VOLUNTEER'::character varying, 'PUBLIC'::character varying, 'ASSISTED'::character varying])::text[]))),
    CONSTRAINT sys_user_status_check CHECK (((status)::text = ANY ((ARRAY['ACTIVE'::character varying, 'DISABLED'::character varying])::text[])))
);


--
-- Name: sys_user_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.sys_user_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: sys_user_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.sys_user_id_seq OWNED BY public.sys_user.id;


--
-- Name: user_consent; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.user_consent (
    user_id bigint NOT NULL,
    scope character varying(16) NOT NULL,
    policy_version character varying(16) NOT NULL,
    granted_at timestamp with time zone NOT NULL,
    revoked_at timestamp with time zone,
    CONSTRAINT user_consent_scope_check CHECK (((scope)::text = ANY ((ARRAY['HELP'::character varying, 'PROFILE'::character varying])::text[])))
);


--
-- Name: user_reputation; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.user_reputation (
    user_id bigint NOT NULL,
    alpha double precision DEFAULT 3 NOT NULL,
    beta double precision DEFAULT 2 NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT user_reputation_alpha_check CHECK ((alpha > (0)::double precision)),
    CONSTRAINT user_reputation_beta_check CHECK ((beta > (0)::double precision))
);


--
-- Name: volunteer; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.volunteer (
    user_id bigint NOT NULL,
    status character varying(16) NOT NULL,
    skills character varying(16)[] NOT NULL,
    intro character varying(200),
    org_id bigint,
    applied_at timestamp with time zone NOT NULL,
    reviewed_at timestamp with time zone,
    reviewed_by bigint,
    review_comment character varying(200),
    verified_at timestamp with time zone,
    version integer DEFAULT 0 NOT NULL,
    CONSTRAINT volunteer_status_check CHECK (((status)::text = ANY ((ARRAY['PENDING'::character varying, 'APPROVED'::character varying, 'REJECTED'::character varying, 'SUSPENDED'::character varying])::text[])))
);


--
-- Name: work_order; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.work_order (
    id bigint NOT NULL,
    event_id bigint NOT NULL,
    org_id bigint,
    status character varying(16) NOT NULL,
    severity smallint NOT NULL,
    sla_deadline timestamp with time zone NOT NULL,
    dispatched_at timestamp with time zone,
    closed_at timestamp with time zone,
    created_at timestamp with time zone NOT NULL,
    version integer DEFAULT 0 NOT NULL,
    CONSTRAINT work_order_severity_check CHECK (((severity >= 1) AND (severity <= 5))),
    CONSTRAINT work_order_status_check CHECK (((status)::text = ANY ((ARRAY['TO_DISPATCH'::character varying, 'DISPATCHED'::character varying, 'ACCEPTED'::character varying, 'PROCESSING'::character varying, 'TO_VERIFY'::character varying, 'CLOSED'::character varying, 'CANCELLED'::character varying])::text[])))
);


--
-- Name: work_order_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.work_order_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: work_order_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.work_order_id_seq OWNED BY public.work_order.id;


--
-- Name: work_order_log; Type: TABLE; Schema: public; Owner: -
--

CREATE TABLE public.work_order_log (
    id bigint NOT NULL,
    order_id bigint NOT NULL,
    action character varying(16) NOT NULL,
    from_status character varying(16),
    to_status character varying(16) NOT NULL,
    operator_id bigint,
    org_id bigint,
    comment character varying(200),
    photo_key character varying(256),
    created_at timestamp with time zone NOT NULL
);


--
-- Name: work_order_log_id_seq; Type: SEQUENCE; Schema: public; Owner: -
--

CREATE SEQUENCE public.work_order_log_id_seq
    START WITH 1
    INCREMENT BY 1
    NO MINVALUE
    NO MAXVALUE
    CACHE 1;


--
-- Name: work_order_log_id_seq; Type: SEQUENCE OWNED BY; Schema: public; Owner: -
--

ALTER SEQUENCE public.work_order_log_id_seq OWNED BY public.work_order_log.id;


--
-- Name: audit_log id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_log ALTER COLUMN id SET DEFAULT nextval('public.audit_log_id_seq'::regclass);


--
-- Name: help_request id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.help_request ALTER COLUMN id SET DEFAULT nextval('public.help_request_id_seq'::regclass);


--
-- Name: metro_entrance id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.metro_entrance ALTER COLUMN id SET DEFAULT nextval('public.metro_entrance_id_seq'::regclass);


--
-- Name: obstacle_event id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_event ALTER COLUMN id SET DEFAULT nextval('public.obstacle_event_id_seq'::regclass);


--
-- Name: obstacle_event_status_log id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_event_status_log ALTER COLUMN id SET DEFAULT nextval('public.obstacle_event_status_log_id_seq'::regclass);


--
-- Name: obstacle_evidence id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_evidence ALTER COLUMN id SET DEFAULT nextval('public.obstacle_evidence_id_seq'::regclass);


--
-- Name: obstacle_report id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_report ALTER COLUMN id SET DEFAULT nextval('public.obstacle_report_id_seq'::regclass);


--
-- Name: ped_edge id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ped_edge ALTER COLUMN id SET DEFAULT nextval('public.ped_edge_id_seq'::regclass);


--
-- Name: ped_node id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ped_node ALTER COLUMN id SET DEFAULT nextval('public.ped_node_id_seq'::regclass);


--
-- Name: report_media id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.report_media ALTER COLUMN id SET DEFAULT nextval('public.report_media_id_seq'::regclass);


--
-- Name: review_task id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.review_task ALTER COLUMN id SET DEFAULT nextval('public.review_task_id_seq'::regclass);


--
-- Name: route_detour id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.route_detour ALTER COLUMN id SET DEFAULT nextval('public.route_detour_id_seq'::regclass);


--
-- Name: sys_org id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.sys_org ALTER COLUMN id SET DEFAULT nextval('public.sys_org_id_seq'::regclass);


--
-- Name: sys_user id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.sys_user ALTER COLUMN id SET DEFAULT nextval('public.sys_user_id_seq'::regclass);


--
-- Name: work_order id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.work_order ALTER COLUMN id SET DEFAULT nextval('public.work_order_id_seq'::regclass);


--
-- Name: work_order_log id; Type: DEFAULT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.work_order_log ALTER COLUMN id SET DEFAULT nextval('public.work_order_log_id_seq'::regclass);


--
-- Data for Name: audit_log; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.audit_log (id, operator_id, action, target_type, target_id, ip, created_at) FROM stdin;
\.


--
-- Data for Name: edge_penalty; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.edge_penalty (edge_id, profile, factor, blocked, updated_at, note) FROM stdin;
-2000004	WC_M	1	t	2026-12-15 14:54:00.116726+08	直梯暂停使用（地铁通 MetroMan 数据版本 2026-10-29）
-2000004	WC_E	1	t	2026-12-15 14:54:00.116726+08	直梯暂停使用（地铁通 MetroMan 数据版本 2026-10-29）
-2000004	STR	1	t	2026-12-15 14:54:00.116726+08	直梯暂停使用（地铁通 MetroMan 数据版本 2026-10-29）
-2000004	LUG	1	t	2026-12-15 14:54:00.116726+08	直梯暂停使用（地铁通 MetroMan 数据版本 2026-10-29）
-2000004	VI	1	t	2026-12-15 14:54:00.116726+08	直梯暂停使用（地铁通 MetroMan 数据版本 2026-10-29）
-2000004	ELD	1	t	2026-12-15 14:54:00.116726+08	直梯暂停使用（地铁通 MetroMan 数据版本 2026-10-29）
\.


--
-- Data for Name: flyway_schema_history; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.flyway_schema_history (installed_rank, version, description, type, script, checksum, installed_by, installed_on, execution_time, success) FROM stdin;
1	1	schema	SQL	V1__schema.sql	-97444066	inchway	2026-12-15 14:53:59.64401	284	t
2	2	functions	SQL	V2__functions.sql	1116987180	inchway	2026-12-15 14:53:59.964689	3	t
3	3	seed taxonomy	SQL	V3__seed_taxonomy.sql	-2085398793	inchway	2026-12-15 14:53:59.978359	2	t
4	4	users orgs	SQL	V4__users_orgs.sql	-737763313	inchway	2026-12-15 14:53:59.98746	6	t
5	5	review	SQL	V5__review.sql	1184397740	inchway	2026-12-15 14:54:00.000376	6	t
6	6	work orders	SQL	V6__work_orders.sql	-807490567	inchway	2026-12-15 14:54:00.014421	5	t
7	7	stats indexes	SQL	V7__stats_indexes.sql	-951565991	inchway	2026-12-15 14:54:00.026001	2	t
8	8	routing	SQL	V8__routing.sql	1426808951	inchway	2026-12-15 14:54:00.033856	3	t
9	9	help	SQL	V9__help.sql	1254284786	inchway	2026-12-15 14:54:00.042822	4	t
10	10	volunteers	SQL	V10__volunteers.sql	-1466055125	inchway	2026-12-15 14:54:00.053001	3	t
11	11	pilot zones	SQL	V11__pilot_zones.sql	-2023749666	inchway	2026-12-15 14:54:00.062324	3	t
12	12	edge origin	SQL	V12__edge_origin.sql	125110851	inchway	2026-12-15 14:54:00.071062	1	t
13	13	report timeline	SQL	V13__report_timeline.sql	210274174	inchway	2026-12-15 14:54:00.076954	5	t
14	14	consent pii	SQL	V14__consent_pii.sql	265127480	inchway	2026-12-15 14:54:00.088894	1	t
15	\N	pilot network	SQL	R__pilot_network.sql	-1180593156	inchway	2026-12-15 14:54:00.095475	17	t
\.


--
-- Data for Name: help_request; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.help_request (id, requester_id, status, need_type, note, geom, radius_m, volunteer_id, idempotency_key, broadcast_at, created_at, matched_at, arrived_at, finished_at, cancelled_by, version, note_enc, coarsened_at, anonymized_at) FROM stdin;
\.


--
-- Data for Name: metro_entrance; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.metro_entrance (id, station_name, entrance_code, node_id, has_elevator, escalator, has_ramp, source, verified_at) FROM stdin;
1	花庄站	A	9039109137	t	NONE	t	MANUAL	2026-12-02 00:00:00+08
2	花庄站	B	9039109136	f	NONE	f	MANUAL	2026-12-02 00:00:00+08
3	花庄站	C	9039109139	t	NONE	t	MANUAL	2026-12-02 00:00:00+08
4	花庄站	D	9039109138	f	NONE	t	MANUAL	2026-12-02 00:00:00+08
\.


--
-- Data for Name: obstacle_event; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.obstacle_event (id, type_code, severity, status, geom, pos_sigma_m, edge_id, edge_fraction, log_odds, log_odds_at, next_transition_at, evidence_count, reporter_count, previous_event_id, recurrence_count, expected_end_at, first_seen_at, last_evidence_at, version) FROM stdin;
\.


--
-- Data for Name: obstacle_event_status_log; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.obstacle_event_status_log (id, event_id, from_status, to_status, created_at) FROM stdin;
\.


--
-- Data for Name: obstacle_evidence; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.obstacle_evidence (id, event_id, kind, user_id, report_id, reliability, ai_prob, weight, delta_log_odds, log_odds_after, status_after, created_at) FROM stdin;
\.


--
-- Data for Name: obstacle_report; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.obstacle_report (id, user_id, status, geom, accuracy_m, heading_deg, loc_source, ai_result, ai_model, ai_prompt_ver, ai_prob, user_type_code, user_severity, slope_measured_pct, reported_end_at, event_id, idempotency_key, created_at, ai_done_at, submitted_at) FROM stdin;
\.


--
-- Data for Name: obstacle_type; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.obstacle_type (code, category, name, example, default_severity, half_life_hours, prior, affects_routing, profile_effect, updated_at, sla_hours) FROM stdin;
A01	A	盲道被车辆占压	共享单车、电动车停在盲道上	3	2	0.3	t	{"VI": 3, "ELD": 1.2, "LUG": 1.2, "STR": 1.3, "WC_E": 1.5, "WC_M": 1.5}	2026-12-15 14:53:59.981537+08	\N
A02	A	盲道被摊位或杂物占用	摊位、垃圾桶、快递堆放	3	12	0.3	t	{"VI": 3, "ELD": 1.2, "LUG": 1.2, "STR": 1.3, "WC_E": 1.5, "WC_M": 1.5}	2026-12-15 14:53:59.981537+08	\N
A03	A	盲道中断或缺失	断头盲道、路口不衔接	3	\N	0.3	t	{"VI": 2.5, "ELD": 1, "LUG": 1, "STR": 1, "WC_E": 1, "WC_M": 1}	2026-12-15 14:53:59.981537+08	\N
A04	A	盲道破损或松动	砖块缺失、翘起	2	720	0.3	t	{"VI": 2, "ELD": 1.5, "LUG": 1.2, "STR": 1.2, "WC_E": 1.1, "WC_M": 1.2}	2026-12-15 14:53:59.981537+08	\N
A05	A	盲道导向错误	通向树池、电线杆、墙体	4	\N	0.3	t	{"VI": 4, "ELD": 1, "LUG": 1, "STR": 1, "WC_E": 1, "WC_M": 1}	2026-12-15 14:53:59.981537+08	\N
B01	B	缘石坡道缺失	路口只有路缘石台阶	4	\N	0.3	t	{"VI": 1, "ELD": 2, "LUG": 2, "STR": 3, "WC_E": "BLOCK", "WC_M": "BLOCK"}	2026-12-15 14:53:59.981537+08	\N
B02	B	坡道坡度超标	实测陡于 1:12	3	\N	0.3	t	{"VI": 1, "ELD": 1.5, "LUG": 1.3, "STR": 1.5, "WC_E": 1.5, "WC_M": "SLOPE_RULE"}	2026-12-15 14:53:59.981537+08	\N
B03	B	坡口高差过大	坡道与车行道之间有明显台阶	3	\N	0.3	t	{"VI": 1, "ELD": 1.5, "LUG": 1.5, "STR": 1.5, "WC_E": 2, "WC_M": 3}	2026-12-15 14:53:59.981537+08	\N
B04	B	坡道被阻挡	车辆或杂物堵住坡道口	4	3	0.3	t	{"VI": 1.5, "ELD": 1.5, "LUG": 2, "STR": 3, "WC_E": "BLOCK", "WC_M": "BLOCK"}	2026-12-15 14:53:59.981537+08	\N
B05	B	台阶无替代坡道	只有台阶，没有坡道或电梯	4	\N	0.3	t	{"VI": 1.2, "ELD": 2, "LUG": 2.5, "STR": 3, "WC_E": "BLOCK", "WC_M": "BLOCK"}	2026-12-15 14:53:59.981537+08	\N
C01	C	人行道被占、净宽不足	机动车违停、店铺外摆占道	3	6	0.3	t	{"VI": 2, "ELD": 1.5, "LUG": 1.5, "STR": 1.8, "WC_E": 2, "WC_M": 2}	2026-12-15 14:53:59.981537+08	\N
C02	C	施工围挡或临时封闭	道路施工	4	168	0.3	t	{"VI": "BLOCK", "ELD": "BLOCK", "LUG": "BLOCK", "STR": "BLOCK", "WC_E": "BLOCK", "WC_M": "BLOCK"}	2026-12-15 14:53:59.981537+08	\N
C03	C	路面坑洼、井盖缺失或松动	坑洞、井盖	5	168	0.3	t	{"VI": 3, "ELD": 2, "LUG": 1.5, "STR": 2, "WC_E": 2, "WC_M": 3}	2026-12-15 14:53:59.981537+08	\N
C04	C	积水、结冰、湿滑	雨后、冬季	3	3	0.3	t	{"VI": 2, "ELD": 2.5, "LUG": 1.3, "STR": 1.5, "WC_E": 1.5, "WC_M": 2}	2026-12-15 14:53:59.981537+08	\N
C05	C	悬空或低矮障碍	树枝、广告牌下沿低于 2 m	4	168	0.3	t	{"VI": 4, "ELD": 1.2, "LUG": 1, "STR": 1, "WC_E": 1, "WC_M": 1}	2026-12-15 14:53:59.981537+08	\N
D01	D	无障碍电梯停用或检修	地铁站、天桥电梯	4	24	0.3	t	{"VI": 1, "ELD": 3, "LUG": 4, "STR": 5, "WC_E": "BLOCK", "WC_M": "BLOCK"}	2026-12-15 14:53:59.981537+08	\N
D02	D	无障碍卫生间不可用	锁闭、挪作他用	2	168	0.3	f	{"VI": 1, "ELD": 1, "LUG": 1, "STR": 1, "WC_E": 1, "WC_M": 1}	2026-12-15 14:53:59.981537+08	\N
D03	D	过街提示音装置故障	盲人过街提示音不响	3	336	0.3	t	{"VI": 2, "ELD": 1, "LUG": 1, "STR": 1, "WC_E": 1, "WC_M": 1}	2026-12-15 14:53:59.981537+08	\N
D04	D	扶手缺失或损坏	坡道、台阶扶手	2	720	0.3	t	{"VI": 1.5, "ELD": 2, "LUG": 1, "STR": 1, "WC_E": 1, "WC_M": 1.2}	2026-12-15 14:53:59.981537+08	\N
E99	E	其他（需人工判定）	—	2	72	0.3	t	{"VI": 1.2, "ELD": 1.2, "LUG": 1.2, "STR": 1.2, "WC_E": 1.2, "WC_M": 1.2}	2026-12-15 14:53:59.981537+08	\N
\.


--
-- Data for Name: ped_edge; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.ped_edge (id, source, target, edge_type, length_m, slope_pct, width_m, surface, tactile, kerb_height_cm, signal, audible_signal, geom, updated_at, zone, origin) FROM stdin;
-2500004	10216221194	10240135123	FOOTWAY	22.7	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000000C395BE52E2C5D40F0DFBC38F1ED4340C2BF081A332C5D400EFF9F79EFED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	GAP
-2500003	10240135146	10240135148	FOOTWAY	14.78	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000B6700FF8322C5D40BCE9961DE2ED4340FCCEE5BC352C5D404B62FF2BE1ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	GAP
-2500002	10240135117	10240135135	FOOTWAY	13.55	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000001690ACB2252C5D40B60EB33CB4ED4340C27174F0272C5D4069914836B2ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	GAP
-2500001	10240135131	10240135166	FOOTWAY	12.76	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000046894CAF032C5D404AE5924F34ED43408C01C8BF052C5D409327FF4932ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	GAP
-2000011	9039109138	-2000001	STAIRS	125.65	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000001831A2A30B2C5D40018750A566ED434040DB6AD6192C5D40486DE2E47EED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	STATION
-2000010	10240135116	9039109138	FOOTWAY	21.38	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000004DB791570C2C5D40DB1F837060ED43401831A2A30B2C5D40018750A566ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	STATION
-2000009	9039109139	-2000001	ELEVATOR	199.83	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000004BEDA06D102C5D405D6276604AED434040DB6AD6192C5D40486DE2E47EED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	STATION
-2000008	9039109139	-2000001	STAIRS	199.83	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000004BEDA06D102C5D405D6276604AED434040DB6AD6192C5D40486DE2E47EED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	STATION
-2000007	10701234771	9039109139	FOOTWAY	8.06	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000E025DD3B0F2C5D40ED2296DE48ED43404BEDA06D102C5D405D6276604AED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	STATION
-2000006	9039109136	-2000001	STAIRS	173.68	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000031ED9BFB2B2C5D40946F1173A4ED434040DB6AD6192C5D40486DE2E47EED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	STATION
-2000005	11866848639	9039109136	FOOTWAY	46.6	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000D692E92B232C5D408F5CED17A2ED434031ED9BFB2B2C5D40946F1173A4ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	STATION
-2000004	9039109137	-2000001	ELEVATOR	150.97	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000145E82531F2C5D40C9207711A6ED434040DB6AD6192C5D40486DE2E47EED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	STATION
-2000003	9039109137	-2000001	STAIRS	150.97	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000145E82531F2C5D40C9207711A6ED434040DB6AD6192C5D40486DE2E47EED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	STATION
-2000002	11866848639	9039109137	FOOTWAY	24.15	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000D692E92B232C5D408F5CED17A2ED4340145E82531F2C5D40C9207711A6ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	STATION
242214783000	2497279488	11500136046	FOOTWAY	246.75	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000008A82CFC595375D407674B7465FE7434090FC1C7A66375D40E84F768E5CE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214783001	11500136046	2497279578	FOOTWAY	515.49	0	\N	\N	f	\N	\N	\N	0102000020E61000000300000090FC1C7A66375D40E84F768E5CE743401BCC704D4B375D40965753FE5AE743404C8E3BA503375D404AF48D4358E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214784000	2497279503	11500136034	FOOTWAY	284.1	0	\N	\N	f	\N	\N	\N	0102000020E61000000300000027254E3885375D40C62D8B2E14E843409ECE15A584375D402D1911D610E84340B8C9A8328C375D40A3BA6F6BC1E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214784001	11500136034	2497279488	FOOTWAY	336.76	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000B8C9A8328C375D40A3BA6F6BC1E74340FAB836548C375D400F01D1DDBFE743408A82CFC595375D407674B7465FE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214784002	2497279488	2497279415	FOOTWAY	232.67	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000008A82CFC595375D407674B7465FE743401B41CF0B9C375D40D49409641BE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214784003	2497279415	2497279463	FOOTWAY	278.19	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000001B41CF0B9C375D40D49409641BE74340B2B96A9EA3375D40BC53A63DCAE64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214793000	11821219802	2497279678	FOOTWAY	227.79	0	\N	\N	f	\N	\N	\N	0102000020E610000008000000EC472F0F3E385D403340587CF9E743400924175234385D40B334A61600E84340C380255731385D40EDA2433B02E84340FA298E032F385D406FBDA60705E84340FB57FBE021385D40ECF07CAB1AE8434073F0F1AE1F385D40CD9D4FD31DE84340801AAD591D385D40DF6465451EE843401628733D1B385D407A15BE631DE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214793001	2497279678	2681918038	FOOTWAY	193.23	0	\N	\N	f	\N	\N	\N	0102000020E6100000030000001628733D1B385D407A15BE631DE8434063809FCC1A385D401DE0EE5124E8434029B6DD5F18385D400981012956E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214793002	2681918038	2497279482	FOOTWAY	64.28	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000029B6DD5F18385D400981012956E8434095CB907417385D40BED3090D69E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214793003	2497279482	11529629890	FOOTWAY	167.55	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000095CB907417385D40BED3090D69E843407E3672DD14385D409F84E3439AE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214793004	11529629890	11529629878	FOOTWAY	5.77	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000007E3672DD14385D409F84E3439AE84340CC01CCC614385D40336C94F59BE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214907000	2497281006	2497281012	FOOTWAY	734.01	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000517CC6CF90375D4005453D8E30E64340CE9A690C04375D405D9E735C32E64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214912000	2497281012	2497280994	FOOTWAY	313.79	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000CE9A690C04375D405D9E735C32E64340B66FA42204375D40EF03EB9337E643406F8F94E304375D406A3A96D28EE64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214913000	2497280994	2497281009	FOOTWAY	100.81	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000006F8F94E304375D406A3A96D28EE6434015A353FC04375D4048E7B287ACE64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214915000	2497281009	2497280996	FOOTWAY	317.72	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000015A353FC04375D4048E7B287ACE643408D1E094504375D40246FCA260AE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242214915001	2497280996	2497279578	FOOTWAY	265.09	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000008D1E094504375D40246FCA260AE743404C8E3BA503375D404AF48D4358E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217077000	2497302373	2497302472	FOOTWAY	265.42	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000234E82925D385D405EAD24C33BE74340794375CE2A385D4056174BEC35E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217077001	2497302472	698659548	FOOTWAY	312.42	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000794375CE2A385D4056174BEC35E74340A9503816EF375D406BA054562EE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217077002	698659548	11500136062	FOOTWAY	161.22	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000A9503816EF375D406BA054562EE74340E9ED748CD0375D40DA5ABADD26E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217077003	11500136062	3329455010	FOOTWAY	103.78	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000E9ED748CD0375D40DA5ABADD26E74340C946D6D0BC375D40D01ACDDB22E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217077004	3329455010	2497279415	FOOTWAY	172.72	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000C946D6D0BC375D40D01ACDDB22E743401B41CF0B9C375D40D49409641BE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217078000	2497302487	2497302472	FOOTWAY	228.47	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000007BC84A8226385D4093A751ED78E74340794375CE2A385D4056174BEC35E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217078001	2497302472	2497302359	FOOTWAY	251.61	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000794375CE2A385D4056174BEC35E74340FACACD812F385D4075EA2521ECE64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217078002	2497302359	2497302424	FOOTWAY	258.8	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000FACACD812F385D4075EA2521ECE64340AA32E77434385D40A848CF3EA0E64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217087000	2497302552	2497302359	FOOTWAY	302.98	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000F376DF8CF5375D40FC28D9A0E5E64340FACACD812F385D4075EA2521ECE64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217087001	2497302359	2497302352	FOOTWAY	273.09	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000FACACD812F385D4075EA2521ECE64340B50C82D863385D40AF9A4242EFE64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217087002	2497302352	2497302406	FOOTWAY	435.44	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000B50C82D863385D40AF9A4242EFE64340BAF0283AB7385D400BFB2C85F6E64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217088000	2497302476	3329455030	FOOTWAY	121.82	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000C493DDCCE8375D406D74CE4F71E743406552431B00385D407DEDF4DE73E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217088001	3329455030	2497302487	FOOTWAY	200.95	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000006552431B00385D407DEDF4DE73E743407BC84A8226385D4093A751ED78E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217088002	2497302487	2497302541	FOOTWAY	266.09	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000007BC84A8226385D4093A751ED78E7434043311E4A59385D40A6F919CD80E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217088003	2497302541	2497302373	FOOTWAY	235.34	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000043311E4A59385D40A6F919CD80E74340234E82925D385D405EAD24C33BE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217088004	2497302373	2497302352	FOOTWAY	261.66	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000234E82925D385D405EAD24C33BE74340B50C82D863385D40AF9A4242EFE64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217088005	2497302352	11529630026	FOOTWAY	128.99	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000B50C82D863385D40AF9A4242EFE643406DE11EF065385D406941DE61C9E64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
242217088006	11529630026	2497302531	FOOTWAY	164.93	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000006DE11EF065385D406941DE61C9E64340A1EB0C9D68385D40112C58F498E64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
254301419000	11520184818	11520184842	FOOTWAY	133.85	0	\N	PAVED	f	\N	\N	\N	0102000020E6100000030000009873DF2010385D40CE07BAAC78E54340579B5A1110385D40503CC2C47AE5434071D8C7540B385D40A83462669FE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
254301419001	11520184842	2497258328	FOOTWAY	584.75	0	\N	PAVED	f	\N	\N	\N	0102000020E61000000400000071D8C7540B385D40A83462669FE54340181D35CB0A385D40DC210F8EA3E54340D9113DDF05385D40C6B3BA8BE6E54340FAE6A331FF375D40987A27B04AE64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
261411960000	2670266659	2670266664	FOOTWAY	106.36	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000003C7606FCD0385D40AA189DE227E64340EA9A24F1CD385D4071218FE046E64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
261411961000	2670266664	11520181158	FOOTWAY	395.97	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000EA9A24F1CD385D4071218FE046E6434031CEDF84C2385D4004E04499B2E64340204F8182C1385D4077B00FFCB9E64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
261411961001	11520181158	2497302406	FOOTWAY	212.47	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000204F8182C1385D4077B00FFCB9E6434004B80F2FBE385D40AC87D459D2E64340BAF0283AB7385D400BFB2C85F6E64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
261411961002	2497302406	11520181155	FOOTWAY	35.69	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000BAF0283AB7385D400BFB2C85F6E64340A946544DB5385D40B8F1DD9C00E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
261411961003	11520181155	11520184743	FOOTWAY	163.54	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000A946544DB5385D40B8F1DD9C00E74340C64DB27AAC385D40715D8CDC2EE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
261411961004	11520184743	11520184692	FOOTWAY	16.9	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000C64DB27AAC385D40715D8CDC2EE74340D29F47D6AB385D4087EF0E3A32E743400D00B095AB385D40DAB91FA633E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
261411961005	11520184692	11520184706	FOOTWAY	282.17	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000000D00B095AB385D40DAB91FA633E74340569BFF579D385D4069311DDF83E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
261411961006	11520184706	11520184705	FOOTWAY	58.86	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000569BFF579D385D4069311DDF83E74340CF36925F9A385D4090172D9B94E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
261411961007	11520184705	698659559	FOOTWAY	243.87	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000CF36925F9A385D4090172D9B94E743409A547E6399385D40DB125E279AE74340CF8F75278E385D4090F9DBF9D9E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526597000	2497258328	2497258410	FOOTWAY	105.34	0	\N	PAVED	f	\N	\N	\N	0102000020E610000002000000FAE6A331FF375D40987A27B04AE643401F227F7AFD375D40534B299E69E64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526598000	2497258410	2497302552	FOOTWAY	422.86	0	\N	PAVED	f	\N	\N	\N	0102000020E6100000030000001F227F7AFD375D40534B299E69E6434023B3C414F6375D4070E2F5AADFE64340F376DF8CF5375D40FC28D9A0E5E64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526598001	2497302552	698659548	FOOTWAY	249.02	0	\N	PAVED	f	\N	\N	\N	0102000020E610000002000000F376DF8CF5375D40FC28D9A0E5E64340A9503816EF375D406BA054562EE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526598002	698659548	2497302476	FOOTWAY	229.62	0	\N	PAVED	f	\N	\N	\N	0102000020E610000002000000A9503816EF375D406BA054562EE74340C493DDCCE8375D406D74CE4F71E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526598003	2497302476	3329455032	FOOTWAY	150.97	0	\N	PAVED	f	\N	\N	\N	0102000020E610000002000000C493DDCCE8375D406D74CE4F71E74340AF04F7A8E4375D4021FB6A589DE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526598004	3329455032	2670266733	FOOTWAY	200.02	0	\N	PAVED	f	\N	\N	\N	0102000020E610000005000000AF04F7A8E4375D4021FB6A589DE74340759C91F7E0375D40F5DA6CACC4E7434016AEFD53E0375D404593D5BECAE74340C9891B5CDF375D40FF0F66C9D2E74340A03B1CB8DE375D403EED4B91D7E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526600000	2681918013	2497279678	FOOTWAY	64.59	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000016F1E72510385D404391EEE714E843401628733D1B385D407A15BE631DE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526601000	2681918035	2681918013	FOOTWAY	206.4	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000C26279FC03385D40C634D3BD4EE84340BFC062C309385D408E8AA4822FE8434016F1E72510385D404391EEE714E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526602000	2681918013	11821219801	FOOTWAY	173.52	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000016F1E72510385D404391EEE714E84340984572431D385D40FB84FDE8E5E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526603000	7644902115	11559397473	FOOTWAY	17.39	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000A3073E06AB385D402E1A321EA5E84340928B7B3DA9385D408EE0EB10A4E8434086B5E7E8A7385D409B046F48A3E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526605000	2681918054	11529630001	FOOTWAY	142.42	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000DEA1725D42375D405307793D98E84340FC896FCD42375D40815F7E0283E843402AF1CA3F44375D4027E8E5666EE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526605001	11529630001	11529629995	FOOTWAY	226.48	0	\N	\N	f	\N	\N	\N	0102000020E6100000030000002AF1CA3F44375D4027E8E5666EE84340D720826044375D40BD51D0926CE84340764E588748375D40FB4C07FC2BE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526605002	11529629995	11559379061	FOOTWAY	20.66	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000764E588748375D40FB4C07FC2BE84340DBFCBFEA48375D40FE92F9EC25E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526605003	11559379061	2681918026	FOOTWAY	6.68	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000DBFCBFEA48375D40FE92F9EC25E84340CFF2E1FE48375D40298EA8F523E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526606000	2681918020	11529629923	FOOTWAY	280.46	0	\N	\N	f	\N	\N	\N	0102000020E610000005000000B1E6B63302375D401790076C18E84340F9C32A3902375D40617C879114E84340E16A532B02375D40EB85A7FC10E84340C368B16F02375D40834B6CE3F4E743401CF631D502375D4077CDF5C7C5E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526606001	11529629923	11529629922	FOOTWAY	55.85	0	\N	\N	f	\N	\N	\N	0102000020E6100000040000001CF631D502375D4077CDF5C7C5E7434064D3A5DA02375D4096067E54C3E74340BDEDF8E502375D402E20B41EBEE74340ABC722F202375D40BB833353B5E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526606002	11529629922	2497279578	FOOTWAY	316.22	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000ABC722F202375D40BB833353B5E7434052ADCFE602375D4000A6B1625DE743404C8E3BA503375D404AF48D4358E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526607000	2497279578	11529629921	FOOTWAY	317	0	\N	\N	f	\N	\N	\N	0102000020E6100000030000004C8E3BA503375D404AF48D4358E7434039AAE4AD04375D40A1759EC25BE7434051BEA08504375D407AC2B755B5E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526607001	11529629921	11529629924	FOOTWAY	55.24	0	\N	\N	f	\N	\N	\N	0102000020E61000000300000051BEA08504375D407AC2B755B5E7434004C5347804375D402244E856BEE74340DA2E7E6404375D403CE3569CC5E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526607002	11529629924	2681918023	FOOTWAY	280.88	0	\N	\N	f	\N	\N	\N	0102000020E610000005000000DA2E7E6404375D403CE3569CC5E743407B6EFCE403375D404DC2E0F5F4E743405D1036E103375D40E053EF5F0FE84340C83956CE03375D40E4FE7E8C14E84340E6AE25E403375D405F56725F18E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526609000	2497279674	2681918035	FOOTWAY	162.77	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000BAF1930FE6375D408B05741541E84340EED68DD200385D40B58762974DE84340C26279FC03385D40C634D3BD4EE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526609001	2681918035	2681918038	FOOTWAY	109.23	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000C26279FC03385D40C634D3BD4EE8434029B6DD5F18385D400981012956E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
262526609002	2681918038	2497279606	FOOTWAY	310.28	0	\N	\N	f	\N	\N	\N	0102000020E61000000400000029B6DD5F18385D400981012956E8434065CCB8043B385D40EC9EE17261E84340D8F8A7AF42385D40C0F91E3F65E8434089867B1B51385D407F130A1170E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
317916359000	355783005	3329427978	FOOTWAY	7.94	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000005125146C6D2C5D40C1F231699DED4340D4484BE56D2C5D40FECE9B2F9BED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
317916359001	3329427978	11987164305	FOOTWAY	160.63	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000D4484BE56D2C5D40FECE9B2F9BED434044B63D8B6F2C5D4002EDB36F93ED434076DC9502772C5D40D45F54F76DED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
326318530000	3329455049	3329455048	FOOTWAY	29.78	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000007D1F0E12A2375D409DEBA0B71DE84340211510A49C375D40E647B2FD1AE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
326318531000	3329455048	11985443913	FOOTWAY	5.98	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000211510A49C375D40E647B2FD1AE84340B66455849B375D40B134F0A31AE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
326318531001	11985443913	2497279503	FOOTWAY	127.34	0	\N	\N	f	\N	\N	\N	0102000020E610000005000000B66455849B375D40B134F0A31AE843405EAC5E349A375D409968EB3B1AE84340C4639A4498375D401157CEDE19E84340D956581586375D4023C8F77B18E8434027254E3885375D40C62D8B2E14E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
326318553000	3329455006	2497279415	FOOTWAY	459.12	0	\N	\N	f	\N	\N	\N	0102000020E6100000030000005A47551344375D40B2B0F1AA18E7434058F2C2E798375D40E0E0664C1CE743401B41CF0B9C375D40D49409641BE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
326318555000	3329455033	3329455030	FOOTWAY	163.05	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000BC6B1A25F9375D40F44F70B1A2E7434006D7DCD1FF375D409FE5797077E743406552431B00385D407DEDF4DE73E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
326318556000	3329455000	3329455010	FOOTWAY	227.08	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000AB21718FA5375D40ACE1C73D02E743402D62331BBF375D40081AD8CF07E74340C946D6D0BC375D40D01ACDDB22E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
326318558000	3329455032	3329455033	FOOTWAY	108.33	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000AF04F7A8E4375D4021FB6A589DE74340BC6B1A25F9375D40F44F70B1A2E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
326318558001	3329455033	11985528103	FOOTWAY	183.89	0	\N	\N	f	\N	\N	\N	0102000020E610000007000000BC6B1A25F9375D40F44F70B1A2E7434094D0A79F01385D4023105432A5E743409EDFE64306385D4004A9B981A7E7434000F26FE10A385D40252B757FABE74340AF1F07CA12385D4063E87D88B2E743408A2947B714385D404210D6B5ACE743401E9ECA0E16385D40C82EAC76A8E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
326318558002	11985528103	2497302487	FOOTWAY	182.8	0	\N	\N	f	\N	\N	\N	0102000020E6100000050000001E9ECA0E16385D40C82EAC76A8E74340F36B35351A385D40693DD7529BE74340E4A837FE1F385D4072231BFE89E743406B2112CF23385D40A7B79AD07FE743407BC84A8226385D4093A751ED78E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
395755351000	11987164303	3329427980	FOOTWAY	52.89	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000427CBB80722C5D406A12BC218DED43408B4E965A6F2C5D40752D10F39BED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
395755351001	3329427980	2639253615	FOOTWAY	8.67	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000008B4E965A6F2C5D40752D10F39BED43407A7077D66E2C5D4044B7A8609EED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
545400815000	10701234772	10701234771	FOOTWAY	5.48	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000003A2CC36E0E2C5D4063DD2EEA49ED4340E025DD3B0F2C5D40ED2296DE48ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
545400815001	10701234771	10701234761	FOOTWAY	291.13	0	\N	\N	f	\N	\N	\N	0102000020E61000000C000000E025DD3B0F2C5D40ED2296DE48ED43408CC5257D102C5D40C4F1D7BF46ED4340D45AE212112C5D4089DF5EE344ED43402625F37E122C5D40493EC0A442ED4340D27F208A132C5D4002A667D542ED4340EBCD03B31D2C5D40FC451A2664ED434018CDCAF6212C5D40154FE2186EED43407561FFD0272C5D409A00683975ED43405C165D282A2C5D402E724F5777ED43404ED2FC312D2C5D40DBFD2AC077ED434064DA4823302C5D401C91949977ED43409FA7A6C9312C5D40A58E441E77ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
701226048000	6585666660	2497280996	FOOTWAY	13.24	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000004C4F58E201375D4084D95FD108E743408D1E094504375D40246FCA260AE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
701226048001	2497280996	6585666662	FOOTWAY	95.28	0	\N	\N	f	\N	\N	\N	0102000020E6100000030000008D1E094504375D40246FCA260AE74340806A172E06375D4055DFF94509E743404E67823C16375D40E1CFF0660DE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
818630012000	7644902092	7644902095	FOOTWAY	311.66	0	\N	\N	f	\N	\N	\N	0102000020E610000005000000CE46F8286D385D401711209E80E843408BA4822F71385D406F2A52616CE843400647C9AB73385D40508C2C9963E84340E8E2CA3475385D40EA4141295AE843409624CFF57D385D40C240C69228E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
818630012001	7644902095	11821219805	FOOTWAY	21.59	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000009624CFF57D385D40C240C69228E843406C2CBC267F385D405F4B7E7A22E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
818630013000	11559379068	7644902101	FOOTWAY	20.25	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000059CFFF6181385D40536FB2B222E84340AC74D25680385D4015110F7228E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
818630013001	7644902101	7644902106	FOOTWAY	316.33	0	\N	\N	f	\N	\N	\N	0102000020E610000007000000AC74D25680385D4015110F7228E843400781F0FC7D385D40D324C2D034E84340C17E3E807B385D40492A53CC41E843402D6C17E478385D4055EFBAC84EE8434022991FC976385D40AEB3C6455AE843405A76D20C73385D40D345AFAB6EE8434062B8DF466F385D406AAD1EE681E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
818630016000	7644902112	7644902095	FOOTWAY	257.18	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000C782C2A04C385D403E1AF3DF28E843409624CFF57D385D40C240C69228E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
818630016001	7644902095	7644902101	FOOTWAY	12.41	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000009624CFF57D385D40C240C69228E84340AC74D25680385D4015110F7228E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
818630016002	7644902101	11985443861	FOOTWAY	189.76	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000AC74D25680385D4015110F7228E84340BE4AE3BCA4385D409EE0ACD227E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
818630018000	11821219806	7644902114	FOOTWAY	22.11	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000003EA8305BD7385D40FBE769C020E843408685A460D7385D40C8A7114427E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
818630018001	7644902114	7644902122	FOOTWAY	455.54	0	\N	\N	f	\N	\N	\N	0102000020E6100000060000008685A460D7385D40C8A7114427E843406E88F19AD7385D40181CCAF55BE8434003E9071AD8385D408F9B2B9496E84340C2B7FAFBD6385D4050AD19749DE843405766005ED5385D40C4978922A4E84340E8A221E3D1385D4085A97702ABE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
849733630000	7927817530	11821219799	FOOTWAY	242.31	0	\N	\N	f	\N	\N	\N	0102000020E6100000060000008281316CDE375D403AD109FC3CE84340F3C64961DE375D40FBDFB65B37E84340FE261422E0375D40390F82E90FE84340E00ACD1AE1375D40892BC2A8FFE74340B12A0CDBE0375D40F1C05B7BFAE743402E94A707E0375D40D08657EDF5E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
914819918000	8498012763	10240135146	FOOTWAY	42.2	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000050E449D2352C5D40D41A39C1EDED4340B6700FF8322C5D40BCE9961DE2ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
914819918001	10240135146	10240135135	FOOTWAY	172.49	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000B6700FF8322C5D40BCE9961DE2ED43409C476A462B2C5D401B9B1DA9BEED4340C27174F0272C5D4069914836B2ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
914819918002	10240135135	11866848639	FOOTWAY	60.07	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000C27174F0272C5D4069914836B2ED4340D692E92B232C5D408F5CED17A2ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
914819918003	11866848639	10240135127	FOOTWAY	642.53	0	\N	\N	f	\N	\N	\N	0102000020E610000007000000D692E92B232C5D408F5CED17A2ED4340E1BB28D5192C5D40229FFC8282ED4340242713B70A2C5D4000B7DDBA51ED43404B123A9E052C5D40B907D79244ED434000B84890002C5D40A3C8FF8936ED4340E29B5C42F42B5D401C107C670FED434051C9EF23ED2B5D4016FFD2FDF7EC4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
914819922000	8083572773	10240135131	FOOTWAY	215.96	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000031E6536CF12B5D40C727092EFBEC434046894CAF032C5D404AE5924F34ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
914819922001	10240135131	10240135148	FOOTWAY	643.24	0	\N	\N	f	\N	\N	\N	0102000020E61000000800000046894CAF032C5D404AE5924F34ED4340D404F63D0F2C5D40E70C7B9054ED43407A2F63AF1C2C5D4006781C5080ED4340A034D428242C5D405820D50B99ED4340F08AE07F2B2C5D40ABAEE87BB2ED434006065ACB2E2C5D4086EFB380BFED434028D0CC38322C5D404ECD8A4DD0ED4340FCCEE5BC352C5D404B62FF2BE1ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
914819922002	10240135148	10240135149	FOOTWAY	48.68	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000FCCEE5BC352C5D404B62FF2BE1ED4340D1CDFE40392C5D4068C06A76EEED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
975378296000	3985943537	3329427978	FOOTWAY	246.83	0	\N	\N	f	\N	\N	\N	0102000020E61000000500000037B68DF5432C5D40FAB5F5D37FED434076F2333F482C5D40194EE3288AED4340EC7882B34A2C5D40594BA6AF8CED43400D912E91662C5D404D309C6B98ED4340D4484BE56D2C5D40FECE9B2F9BED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
975378296001	3329427978	3329427980	FOOTWAY	8.03	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000D4484BE56D2C5D40FECE9B2F9BED43408B4E965A6F2C5D40752D10F39BED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035616000	10216220484	10216220517	FOOTWAY	91.46	0	\N	\N	f	\N	\N	\N	0102000020E61000000300000052E053EFDF2B5D40745314F93FED43400607C5A0DD2B5D40FC02D59A41ED434025C4A6DFCF2B5D40152642D94AED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035632000	10216220639	10216220638	FOOTWAY	8.09	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000BD474783252C5D403130E186CEED4340FF3C0D18242C5D40B4F4577ECFED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035633000	10216220641	10216220640	FOOTWAY	7.75	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000FAADE7B5232C5D40C935AA78C8ED4340A7FADF5B222C5D40633CEF6BC9ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035634000	10216220643	10216220642	FOOTWAY	8.07	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000A3F08FAD1D2C5D408BDD3EABCCED4340203A4E1B1F2C5D402D9386BFCBED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035635000	10216220645	10216220644	FOOTWAY	7.87	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000004826F103212C5D408C42DCE6D7ED434000153367222C5D40C2B7FAFBD6ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035636000	10216220656	10216220655	FOOTWAY	34.54	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000003082C64C222C5D40D19A7A38DCED4340E55E6056282C5D4050B46103D8ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035638000	10216220657	10216220643	FOOTWAY	54.64	0	\N	\N	f	\N	\N	\N	0102000020E610000009000000AD7598E5212C5D40FCFF3861C2ED4340A876E162202C5D4072BAD16CC3ED43403369F8BB1C2C5D40C4C661D5C5ED4340A469F57A1C2C5D40000D2549C6ED4340637A67591C2C5D40A6C123E0C6ED4340697F564F1C2C5D40F9A5D997C7ED4340C299A95A1C2C5D406AA33A1DC8ED43408C27277F1C2C5D40BD59DEB0C8ED4340A3F08FAD1D2C5D408BDD3EABCCED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035638001	10216220643	10216220645	FOOTWAY	41.9	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000A3F08FAD1D2C5D408BDD3EABCCED43404826F103212C5D408C42DCE6D7ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035638002	10216220645	10216220656	FOOTWAY	16.11	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000004826F103212C5D408C42DCE6D7ED43403082C64C222C5D40D19A7A38DCED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035638003	10216220656	10216220655	FOOTWAY	89.49	0	\N	\N	f	\N	\N	\N	0102000020E61000000F0000003082C64C222C5D40D19A7A38DCED43404D367925242C5D40B640CC6FE2ED43404776A565242C5D407465AB26E3ED4340B82EEBB4242C5D40EB67FBA1E3ED4340F962940C252C5D409DCAB3DCE3ED434058DEFA55252C5D40560449E9E3ED434070AAFFBD252C5D4026529ACDE3ED434097D58569292C5D40EC59C63CE1ED4340F14BFDBC292C5D40758588E5E0ED43401AF9BCE2292C5D40B1B7DE80E0ED434056E35B0E2A2C5D406A392BFDDFED43407F7912222A2C5D40B77A4E7ADFED4340673744262A2C5D40649698C2DEED4340B5029E0F2A2C5D400C51CFCCDDED4340E55E6056282C5D4050B46103D8ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035638004	10216220655	10216220639	FOOTWAY	35.4	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000E55E6056282C5D4050B46103D8ED4340BD474783252C5D403130E186CEED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035638005	10216220639	10216220641	FOOTWAY	22.59	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000BD474783252C5D403130E186CEED4340FAADE7B5232C5D40C935AA78C8ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035638006	10216220641	10216220657	FOOTWAY	22.73	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000FAADE7B5232C5D40C935AA78C8ED4340AD7598E5212C5D40FCFF3861C2ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035638007	10216220657	10216221231	FOOTWAY	126.17	0	\N	\N	f	\N	\N	\N	0102000020E61000000D000000AD7598E5212C5D40FCFF3861C2ED43400FBE8B521D2C5D40452BF702B3ED4340F1D58EE21C2C5D40F360E696B1ED4340862238891C2C5D402FDBF3A1B0ED43401B86EA411C2C5D405EA74709B0ED4340D4635B061C2C5D40531333B1AFED4340333E82D11B2C5D40DC6C077EAFED4340F237EB9D1B2C5D40A0826852AFED434093D38D661B2C5D409B215514AFED4340CE33F6251B2C5D40711871A6AEED4340931B45D61A2C5D401E34BBEEADED43402E6DDD721A2C5D404843D7CFACED4340A14B38F4162C5D40D76A0F7BA1ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035638008	10216221231	10216220484	FOOTWAY	600.61	0	\N	\N	f	\N	\N	\N	0102000020E610000019000000A14B38F4162C5D40D76A0F7BA1ED4340C6D166E6132C5D400CA36A0597ED4340A139A1C6F32B5D401F51FC732CED43408F899466F32B5D40C6DD205A2BED4340AD5D24FEF22B5D40B58CD47B2AED43405AD5928EF22B5D4002A0E5D429ED43408ACFF819F22B5D409DDA745F29ED4340312B6FA2F12B5D40DF3FCC1429ED4340AE073829F12B5D4074D190F128ED4340C0A3D7B0F02B5D404A52E3EF28ED4340C71E903AF02B5D405085E40929ED4340B5577AC8EF2B5D40742DB53929ED4340B5CD435CEF2B5D40624CFA7B29ED43405E49F25CDF2B5D400F0F61FC34ED43409A362DC2DE2B5D409149A18735ED43402F6CCD56DE2B5D4073BA2C2636ED43400BADF314DE2B5D40F6227FD536ED4340BE9C7EF5DD2B5D407286E28E37ED4340005EFAF2DD2B5D402BA6D24F38ED434029F4B006DE2B5D40A104471339ED43402922C32ADE2B5D40C56460D339ED4340234BE658DE2B5D40D6879A8D3AED43407072648ADE2B5D402F713F3B3BED4340FF5A5EB9DE2B5D4011E2CAD93BED434052E053EFDF2B5D40745314F93FED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035638009	10216220484	10216220503	FOOTWAY	318.9	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000052E053EFDF2B5D40745314F93FED43408CD0741BF92B5D401F1494A295ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035685000	10216221192	10216221194	FOOTWAY	40.09	0	\N	\N	f	\N	\N	\N	0102000020E61000000C0000007AF02433282C5D4007A6892DF3ED43403C670B082D2C5D402CFEA5FBEFED434084A0A3552D2C5D4032D582CDEFED4340D1DE2A992D2C5D40D9A326B0EFED43408341E3D32D2C5D40F7EAE3A1EFED43403088A3062E2C5D404AE93EA5EFED4340CB9184332E2C5D403EDF60B9EFED4340E81D5D5B2E2C5D40FC4BF7DFEFED4340B3ABDA7F2E2C5D40852F0219F0ED4340895A3FA22E2C5D406D495865F0ED434000EA61C32E2C5D40B499F9C4F0ED43400C395BE52E2C5D40F0DFBC38F1ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035685001	10216221194	10216221193	FOOTWAY	75.02	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000000C395BE52E2C5D40F0DFBC38F1ED4340A47213B5342C5D40D987067305EE4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035688000	10216220517	10216221234	FOOTWAY	722.03	0	\N	\N	f	\N	\N	\N	0102000020E61000001A00000025C4A6DFCF2B5D40152642D94AED43401F6393A1CF2B5D407A8F8E064BED43401F1E786BCF2B5D404534153D4BED43405A95E93CCF2B5D4033535A7F4BED434007697C15CF2B5D40D9AB34CE4BED434090D959F4CE2B5D408C3CFF2C4CED4340F5E681D9CE2B5D404A05BA9B4CED43406D3189C4CE2B5D40D344E91C4DED434061F998B4CE2B5D404F7A3AB24DED43409C9E1CAACE2B5D407FE4315E4EED4340C001D2A3CE2B5D408A027D224FED4340495BA670CE2B5D402783482B63ED43409B5CE73AE82B5D403609394AB9ED4340B8509E1E002C5D4006FEA666C5ED4340BDF0941F022C5D40CA0DD0C7C6ED43400DD1D7E2092C5D40C286A757CAED4340779263A10C2C5D408CC9D1D2CBED4340B78F26280F2C5D40382163A4CDED43402DE86278112C5D400D54C6BFCFED434037BB5A93132C5D40A626C11BD2ED4340D7080E79152C5D40E11E95ACD4ED434000B0952B172C5D4056010869D7ED4340B2B0F1AA182C5D404F948444DAED43404C2A64F8192C5D40659CD035DDED434063DCC3141B2C5D400A5F0432E0ED43408C86E7001C2C5D4044E10E2FE3ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035690000	10216221235	10216221192	FOOTWAY	72.85	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000D17F6A172E2C5D40A36E0CA606EE43407AF02433282C5D4007A6892DF3ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1117035690001	10216221192	10216221231	FOOTWAY	296.95	0	\N	\N	f	\N	\N	\N	0102000020E61000000B0000007AF02433282C5D4007A6892DF3ED434016B545E31A2C5D40A0185932C7ED434028C7AEFE192C5D40AD8ACB4CC4ED4340DBD0DE2A192C5D406D5FF6A1C1ED434082D0306B182C5D4009E8740FBFED434012A5BDC1172C5D4017B60B72BCED434012ED7431172C5D40959BA8A5B9ED43400C4746BD162C5D4037291609B7ED43404EC3A684162C5D405CF1C3F7B4ED4340A7C6F07D162C5D40CE28A787B2ED4340A14B38F4162C5D40D76A0F7BA1ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1119592869000	10240135123	10240135117	SIDEWALK	212.89	0	\N	\N	f	\N	\N	\N	0102000020E610000007000000C2BF081A332C5D400EFF9F79EFED4340FF25A94C312C5D40246E0498E8ED434083B4102E2E2C5D40EF4394E5DAED4340317A6EA12B2C5D4061585936CEED43402C64AE0C2A2C5D4006402663C6ED4340C85F5AD4272C5D40DB83B5D6BCED43401690ACB2252C5D40B60EB33CB4ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1119592869001	10240135117	10240135116	SIDEWALK	313.55	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000001690ACB2252C5D40B60EB33CB4ED43404DB791570C2C5D40DB1F837060ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1119592869002	10240135116	10240135111	SIDEWALK	376.64	0	\N	\N	f	\N	\N	\N	0102000020E6100000060000004DB791570C2C5D40DB1F837060ED4340C683D2BC082C5D40450F7C0C56ED43409A345717012C5D40DE173CF141ED43401374C5D6FD2B5D400D31033A38ED4340481F4EBBF32B5D4047B87F1B18ED434034886AA5EB2B5D40783CD285FDEC4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1119592871000	10240135170	10240135166	SIDEWALK	214.31	0	\N	\N	f	\N	\N	\N	0102000020E610000005000000955DD5FEF32B5D407401D479F9EC43409A59F047F62B5D40524E0F6503ED4340FD851E31FA2B5D4098FD158D10ED4340BACC9F25FE2B5D409335EA211AED43408C01C8BF052C5D409327FF4932ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1119592871001	10240135166	10701234772	SIDEWALK	92.06	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000008C01C8BF052C5D409327FF4932ED43403A2CC36E0E2C5D4063DD2EEA49ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1119592871002	10701234772	10240135156	SIDEWALK	579.06	0	\N	\N	f	\N	\N	\N	0102000020E61000000B0000003A2CC36E0E2C5D4063DD2EEA49ED4340573C9A8F102C5D40B33973B44FED4340221EE4501A2C5D4003E4F0EE6DED4340271AFF991C2C5D40884DBF9F75ED43401DE38A8B232C5D401271CEE38BED43408D7857E2262C5D40DC323BE697ED43401E311FB52E2C5D40815D4D9EB2ED4340EEC0EF952F2C5D40028C1D43B6ED434058B329B2312C5D40CE2BE807BFED4340B48C79C2372C5D40EE3D5C72DCED4340539275383A2C5D400142356FE6ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1150363175000	5271313044	10701234778	FOOTWAY	243.8	0	\N	\N	f	\N	\N	\N	0102000020E610000007000000758AFAC93D2C5D40923C7C3E6FED43401CB85E2E3D2C5D40B0A316EF6CED4340212A430B3F2C5D40A68B039E6AED4340457353B93F2C5D4083A7EBE467ED4340C24F1C403F2C5D40CC310F4F65ED4340247EC51A2E2C5D40ED7200B331ED4340DDEBA4BE2C2C5D40B12C3D3F31ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1150363184000	5271313046	5271313044	FOOTWAY	22.77	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000D6A13FD9392C5D40198AE02472ED4340758AFAC93D2C5D40923C7C3E6FED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1150363184001	5271313044	3985943537	FOOTWAY	65.02	0	\N	\N	f	\N	\N	\N	0102000020E610000004000000758AFAC93D2C5D40923C7C3E6FED4340DF7C34E63F2C5D40C3EFA65B76ED4340B495F2B5422C5D406DBFC63F7DED434037B68DF5432C5D40FAB5F5D37FED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1150363185000	10701234761	5271313046	FOOTWAY	45.26	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000009FA7A6C9312C5D40A58E441E77ED4340D6A13FD9392C5D40198AE02472ED4340	2026-12-15 14:54:00.116726+08	HUAZHUANG	OSM
1238061370000	2497279684	11500136024	FOOTWAY	186.58	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000E0A8705FE2375D402789809E61E84340CC9BC3B5DA375D401E3C6E5397E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061371000	11500136030	11500136033	FOOTWAY	267.19	0	\N	\N	f	\N	\N	\N	0102000020E6100000040000007D981826AE375D4023B7CB2324E84340CC41D0D1AA375D4000A2AA532FE8434016629A8EA5375D4047718E3A3AE843400B6F206E98375D4088CE7C186BE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061372000	11500136034	11500136045	FOOTWAY	205.87	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000B8C9A8328C375D40A3BA6F6BC1E74340D25F9E8488375D40508E0244C1E74340859C52B964375D409E8DA6C4BFE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061372001	11500136045	11500136043	FOOTWAY	24.09	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000859C52B964375D409E8DA6C4BFE743408DCAF21A60375D40E525FF93BFE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061372002	11500136043	11500136038	FOOTWAY	120.06	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000008DCAF21A60375D40E525FF93BFE743408127881549375D40F8205F9DBEE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061372003	11500136038	11500136035	FOOTWAY	277.71	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000008127881549375D40F8205F9DBEE7434025DA9FD513375D4034FDC863BCE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061372004	11500136035	11500136037	FOOTWAY	527.95	0	\N	\N	f	\N	\N	\N	0102000020E61000000300000025DA9FD513375D4034FDC863BCE743401AD35D2313375D4056EB692C06E843402E43D25D48375D401424B6BB07E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061373000	11500136043	11500136044	FOOTWAY	253.74	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000008DCAF21A60375D40E525FF93BFE74340C50666E05B375D409CB9D1110AE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061374000	11500136045	11529629915	FOOTWAY	93.65	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000859C52B964375D409E8DA6C4BFE74340261E503665375D40E811482EA4E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061374001	11529629915	11500136046	FOOTWAY	243.14	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000261E503665375D40E811482EA4E743403181B63066375D4081F167D36CE7434090FC1C7A66375D40E84F768E5CE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061375000	11500136034	11500136050	FOOTWAY	73.34	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000B8C9A8328C375D40A3BA6F6BC1E7434064B14D2A9A375D40DDB243FCC3E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061375001	11500136050	11500136051	FOOTWAY	176.32	0	\N	\N	f	\N	\N	\N	0102000020E61000000300000064B14D2A9A375D40DDB243FCC3E74340EF004F5AB8375D40FE2EC786C9E74340E380A7DAB8375D407E062F55C4E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061375002	11500136051	11500136048	FOOTWAY	224.56	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000E380A7DAB8375D407E062F55C4E74340A4DA4C2ABF375D4016F142DF82E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061375003	11500136048	11500136050	FOOTWAY	406.22	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000A4DA4C2ABF375D4016F142DF82E7434096C338C9A0375D40144CEB257CE7434064B14D2A9A375D40DDB243FCC3E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061376000	11500136051	11500136048	FOOTWAY	476.47	0	\N	\N	f	\N	\N	\N	0102000020E610000004000000E380A7DAB8375D407E062F55C4E74340F49892F6D0375D403A330BFEC8E74340D93EE42DD7375D40E4B622D687E74340A4DA4C2ABF375D4016F142DF82E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061377000	2497302476	11529629899	FOOTWAY	207.36	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000C493DDCCE8375D406D74CE4F71E74340CD391D6DC1375D404D04BBAB68E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1238061377001	11529629899	11500136062	FOOTWAY	662.32	0	\N	\N	f	\N	\N	\N	0102000020E610000009000000CD391D6DC1375D404D04BBAB68E743407AA52C439C375D403A7073CF5FE743401A355F259F375D409D84D21742E743407EDD8E15A1375D40556AF6402BE74340008BFCFAA1375D408BDF14562AE743407C2D4377A4375D406D3C331C2AE74340829DAC62BB375D40E8D5A5EB2EE7434031444E5FCF375D40E006C60B33E74340E9ED748CD0375D40DA5ABADD26E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240009793000	11520137258	11520137241	FOOTWAY	192.1	0	\N	\N	f	\N	\N	\N	0102000020E6100000030000006CB41CE821395D40405E59B3DFE74340106ED7F019395D40C96F7610E0E74340DB15FA6019395D4086D2CDB4B3E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240009796000	11520137255	11520137258	FOOTWAY	62.29	0	\N	\N	f	\N	\N	\N	0102000020E6100000040000006ABFB51325395D40131736B9CEE74340D636C5E322395D405E74C300D3E743402ADC97D821395D4002CF62CED8E743406CB41CE821395D40405E59B3DFE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240009796001	11520137258	11520137259	FOOTWAY	24.58	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000006CB41CE821395D40405E59B3DFE74340D636C5E322395D403755F7C8E6E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240009796002	11520137259	11520137260	FOOTWAY	28.94	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000D636C5E322395D403755F7C8E6E7434046FAA35E26395D4045042D6EEDE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240009796003	11520137267	11520137259	FOOTWAY	145.45	0	\N	\N	f	\N	\N	\N	0102000020E61000000A000000D64A32BC23395D4010316F1F03E843405B80118F1F395D400B4C5DE800E84340684B0CB81D395D40EF3E2201FEE74340B0FD09D31C395D4075A5AF31F9E743408031B66B1D395D4036FC1301F3E743409803F3461C395D405C2C561EEEE74340751607E11B395D40645122D3EBE74340742A74B91C395D40D674988AE8E7434020990E9D1E395D400CEAB69FE7E74340D636C5E322395D403755F7C8E6E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011947000	11520181148	11520184804	FOOTWAY	3.69	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000BE44060319395D403BFB6FCA81E7434088A4710319395D403586EFB380E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011947001	11520184804	11520181149	FOOTWAY	124.24	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000088A4710319395D403586EFB380E7434035BD1F1219395D405A0B58175CE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011947002	11520181152	11520181153	FOOTWAY	16.52	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000004AAD9C62FA385D40ED5A8CCB02E74340742FE69DF9385D40B5BF588407E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011947003	11520181153	11520184775	FOOTWAY	164.95	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000742FE69DF9385D40B5BF588407E74340BA8F920DDA385D40FE63213A04E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011947004	11520184775	11520181155	FOOTWAY	192.01	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000BA8F920DDA385D40FE63213A04E7434014C48A64D9385D40C8AC832804E74340A946544DB5385D40B8F1DD9C00E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011948000	11520181152	11520181158	FOOTWAY	559.79	0	\N	\N	f	\N	\N	\N	0102000020E6100000040000004AAD9C62FA385D40ED5A8CCB02E743409415C3D501395D40DB58E432C9E643402FAC76A801395D400E85CFD6C1E64340204F8182C1385D4077B00FFCB9E64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011949000	11520181148	11520184805	FOOTWAY	30.92	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000BE44060319395D403BFB6FCA81E74340E2EF726C18395D40EFB490DB8AE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011949001	11520184805	11520184787	FOOTWAY	34.14	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000E2EF726C18395D40EFB490DB8AE74340FA62EFC517395D4013F648DE94E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011949002	11520184787	11520184785	FOOTWAY	31.87	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000FA62EFC517395D4013F648DE94E743406BF0BE2A17395D40324CB7369EE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011949003	11520184785	11520181159	FOOTWAY	30.4	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000006BF0BE2A17395D40324CB7369EE74340837A449616395D4093D96A20A7E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011949004	11520181159	11520184783	FOOTWAY	20.36	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000837A449616395D4093D96A20A7E7434018963FDF16395D40305D2D1CADE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011949005	11520184783	11520137241	FOOTWAY	26.73	0	\N	\N	f	\N	\N	\N	0102000020E61000000300000018963FDF16395D40305D2D1CADE743409B2CA4B217395D4046D50A2EB1E74340DB15FA6019395D4086D2CDB4B3E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011950000	11520181159	11520184780	FOOTWAY	102.67	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000837A449616395D4093D96A20A7E74340642FCA2203395D4077764364A2E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011950001	11520184780	11520181163	FOOTWAY	209.43	0	\N	\N	f	\N	\N	\N	0102000020E610000004000000642FCA2203395D4077764364A2E74340D05E7D3CF4385D4073C57BC49EE7434061116855F0385D40E20C5938A4E7434000EE68D2DC385D4002AE75F39EE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011950002	11520181163	11520184778	FOOTWAY	38.91	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000000EE68D2DC385D4002AE75F39EE74340B36AC658DC385D4038F8C264AAE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011950003	11520184778	11520181165	FOOTWAY	53.85	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000B36AC658DC385D4038F8C264AAE743400652184ADC385D40134ABAC1ABE743404DE438A6DD385D408F20F01BBAE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011950004	11520181165	11520184671	FOOTWAY	229.33	0	\N	\N	f	\N	\N	\N	0102000020E6100000070000004DE438A6DD385D408F20F01BBAE743403571BC4CDE385D40F790F0BDBFE74340F4250AE3DD385D40C9D98530C8E74340532BA798DE385D40CDE67118CCE743400635D7C4DD385D401A506F46CDE7434019B4EB39C4385D40EA7AA2EBC2E743402C8A0DCCC0385D40690A534ABEE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011950005	11520184671	11520184673	FOOTWAY	118.68	0	\N	\N	f	\N	\N	\N	0102000020E6100000030000002C8A0DCCC0385D40690A534ABEE74340F2BF4B5FBE385D40932DDC03BEE74340D72E127FB9385D40544B8457DCE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011951000	11520184674	11520184675	FOOTWAY	83.13	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000B2D6506AAF385D40C50666E0DBE74340390A1005B3385D4084AFF902C4E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011951001	11520184675	11520184676	FOOTWAY	91.41	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000390A1005B3385D4084AFF902C4E743409B38B9DFA1385D401C3FF960BEE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011952000	11520184675	11520184746	FOOTWAY	151.45	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000390A1005B3385D4084AFF902C4E74340F55EC65EB9385D40472BAD7598E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011952001	11520184746	11520184749	FOOTWAY	63.33	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000F55EC65EB9385D40472BAD7598E74340E18B4006BC385D40EBC1493F86E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011952002	11520184749	11520184693	FOOTWAY	260.05	0	\N	\N	f	\N	\N	\N	0102000020E61000000B000000E18B4006BC385D40EBC1493F86E743404C288E4DBC385D4063B6645584E7434010977730BD385D40617369577CE7434034B511F4BC385D40FD0F559D7AE74340B17499F5BD385D4072BB3C4272E74340DA4CCF05BF385D4008814BB670E7434098570971C0385D403C0F931568E7434021DFEF61C0385D400D7DC1B865E743400208C490C1385D400BD869FF5EE7434078B988EFC4385D40745C8DEC4AE74340AC504942C7385D4029AECF413CE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011952003	11520184693	11520184772	FOOTWAY	66.31	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000AC504942C7385D4029AECF413CE74340A52E19C7C8385D4004F74DAB32E74340DAC87553CA385D40A9E4524B29E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011952004	11520184772	11520184691	FOOTWAY	211.08	0	\N	\N	f	\N	\N	\N	0102000020E610000006000000DAC87553CA385D40A9E4524B29E743408C9E5BE8CA385D4016A7B5C425E74340CB13083BC5385D40AE36B52220E74340B191DA7ABC385D4057E9EE3A1BE7434066625F57B8385D402166E54D34E74340E4E83B09B6385D405F51007B3BE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011952005	11520184691	11520184692	FOOTWAY	60.63	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000E4E83B09B6385D405F51007B3BE743400D00B095AB385D40DAB91FA633E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011953000	11520184693	11520184695	FOOTWAY	86.46	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000AC504942C7385D4029AECF413CE74340649B0AA7BB385D40175D83633BE743409648580AB7385D4016F5EE343EE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011953001	11520184695	11520184691	FOOTWAY	10.63	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000009648580AB7385D4016F5EE343EE74340E4E83B09B6385D405F51007B3BE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011954000	11520184695	11520184705	FOOTWAY	392.37	0	\N	\N	f	\N	\N	\N	0102000020E61000000B0000009648580AB7385D4016F5EE343EE743400DA43094B8385D4059558A7846E743403EA76ACCB5385D40824D428E52E7434057C4FA50B3385D40284701A260E74340A6811FD5B0385D4076EDC15A6BE7434007F82466AC385D404E863EB37FE7434061606754AA385D40EE6CD96B8BE74340C182458FA9385D40ACEDDC6A8CE74340E003858BA6385D40E131F26899E7434080EF366F9C385D40DD24068195E74340CF36925F9A385D4090172D9B94E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011955000	11520184706	11520184707	FOOTWAY	105.83	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000569BFF579D385D4069311DDF83E743402513A6DE89385D40CD15EF117BE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011955001	11520184707	11520184708	FOOTWAY	75.54	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000002513A6DE89385D40CD15EF117BE74340CD295CEA7B385D40DC93D11275E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011955002	11520184708	11520184718	FOOTWAY	291.28	0	\N	\N	f	\N	\N	\N	0102000020E61000000B000000CD295CEA7B385D40DC93D11275E743409E0AB8E779385D406AF5D55581E74340C22852AB79385D4026A6B0F787E743402084DB357C385D4002D30E2494E7434008115FDC7C385D4077F700DD97E74340D38D0B627B385D40F4972721A2E743404F4D93637C385D406C617193ACE7434044A275F97B385D40D0C4854DAEE74340EDC7DC6B77385D40A068C306B0E74340E82A82A474385D405135D5EEB2E74340274A42226D385D403B7881EDBBE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011955003	11520184718	11520184721	FOOTWAY	98.4	0	\N	\N	f	\N	\N	\N	0102000020E610000004000000274A42226D385D403B7881EDBBE74340BC7C467D6D385D40C9D98530C8E74340F763496F6E385D406144EC5DCDE74340CEA21C716D385D4020E80D9CD8E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011956000	11520184718	11520184731	FOOTWAY	278.22	0	\N	\N	f	\N	\N	\N	0102000020E610000009000000274A42226D385D403B7881EDBBE74340FBF1F2CF67385D4009B42A78C0E74340CF60F82D5F385D40EA7AA2EBC2E743406CBE00B15B385D40E40522D5C1E74340EC0B321356385D406D173F32C2E7434056BCEC3257385D40DE53DE33B7E743404B11CFC856385D405135D5EEB2E7434091A3EF2458385D40872BB17CA7E743400DBCFF345A385D405AFE32CE95E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011956001	11520184731	2497302541	FOOTWAY	80.25	0	\N	\N	f	\N	\N	\N	0102000020E6100000040000000DBCFF345A385D405AFE32CE95E743409CA4F9635A385D4049C78B3B94E7434098079F9C57385D408C4CC0AF91E7434043311E4A59385D40A6F919CD80E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011957000	11520184731	11520184736	FOOTWAY	343.5	0	\N	\N	f	\N	\N	\N	0102000020E6100000060000000DBCFF345A385D405AFE32CE95E743400C01C0B167385D405820D50B99E743402F5805C56A385D4010768A5583E743402EAEF1996C385D40A6C28EB575E74340042CA85E6D385D40425F7AFB73E74340CA5356D375385D407AD10D034CE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011957001	11520184736	2497302373	FOOTWAY	139.04	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000CA5356D375385D407AD10D034CE743404184132C69385D403EB0E3BF40E74340234E82925D385D405EAD24C33BE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011958000	11520184707	11520184741	FOOTWAY	137.31	0	\N	\N	f	\N	\N	\N	0102000020E6100000050000002513A6DE89385D40CD15EF117BE74340E1568B998E385D401B930F8B62E743407C0A80F18C385D40B1581EFF60E743404C24873E8E385D40E5E6655E58E74340FAE648788C385D4009956E0157E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011958001	11520184741	11520184743	FOOTWAY	298.59	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000FAE648788C385D4009956E0157E74340D173B0A396385D4082493B7F24E74340C64DB27AAC385D40715D8CDC2EE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011959000	11520184671	11520184747	FOOTWAY	118.53	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000002C8A0DCCC0385D40690A534ABEE743404158D7B2C6385D40985F178F9CE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011959001	11520184747	11520184744	FOOTWAY	8.52	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000004158D7B2C6385D40985F178F9CE743400B42791FC7385D405E9555229AE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011959002	11520184744	11520184752	FOOTWAY	75.53	0	\N	\N	f	\N	\N	\N	0102000020E6100000030000000B42791FC7385D405E9555229AE74340460C3B8CC9385D403BB13D6997E7434075DE6BADD4385D4051853FC39BE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011959003	11520184752	11520181163	FOOTWAY	43.82	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000075DE6BADD4385D4051853FC39BE7434000EE68D2DC385D4002AE75F39EE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011960000	11520184746	11520184747	FOOTWAY	70.87	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000F55EC65EB9385D40472BAD7598E743404158D7B2C6385D40985F178F9CE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011961000	11520184748	11520184749	FOOTWAY	34.41	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000D93D1E9FB5385D40E07B24CA83E74340E18B4006BC385D40EBC1493F86E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011961001	11520184749	11520184750	FOOTWAY	67.99	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000E18B4006BC385D40EBC1493F86E74340708E84C7C8385D409B2CFF6B8AE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011961002	11520184750	11520184744	FOOTWAY	54.01	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000708E84C7C8385D409B2CFF6B8AE743400B42791FC7385D405E9555229AE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011962000	11520184750	11520184751	FOOTWAY	63.2	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000708E84C7C8385D409B2CFF6B8AE743404671D8C7D4385D400BDC700E8DE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011962001	11520184751	11520184752	FOOTWAY	49.91	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000004671D8C7D4385D400BDC700E8DE7434075DE6BADD4385D4051853FC39BE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011963000	11520184751	11520184756	FOOTWAY	145.9	0	\N	\N	f	\N	\N	\N	0102000020E6100000050000004671D8C7D4385D400BDC700E8DE74340E1078C9AD4385D402463B5F97FE743407C9E3F6DD4385D40D6BCF44075E7434034620BE6D4385D4007A6E4E665E74340279AACF6D5385D40D49E927362E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011963001	11520184756	11520184763	FOOTWAY	238.86	0	\N	\N	f	\N	\N	\N	0102000020E610000008000000279AACF6D5385D40D49E927362E7434060ABA9D1D0385D400399F8FE61E74340500D45CBCB385D4011AF46D15EE743404D373FB4C5385D40FF8B0C175EE7434046297C11C8385D4072929C024FE74340A7E7DD58D0385D405D3DDD2F55E743402EFE5B6ED5385D405CD5480158E74340792DD791D9385D408A671A5E5AE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011963002	11520184763	11520184756	FOOTWAY	33.26	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000792DD791D9385D408A671A5E5AE74340279AACF6D5385D40D49E927362E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011964000	11520184763	11520184801	FOOTWAY	222.17	0	\N	\N	f	\N	\N	\N	0102000020E610000007000000792DD791D9385D408A671A5E5AE7434000EE68D2DC385D401BB8A8BB57E743407BE69B23E1385D40C05DF6EB4EE743404F9DFD37E5385D40E83D84A746E74340AB313212EB385D40EB6F09C03FE74340E5435035FA385D402166E54D34E743402CF015DDFA385D40CEAF41BA33E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011964001	11520184801	11520181153	FOOTWAY	152.42	0	\N	\N	f	\N	\N	\N	0102000020E6100000050000002CF015DDFA385D40CEAF41BA33E743407385D272FB385D4087318E3633E74340268F029FFA385D40EB4669801CE743405CBC6944FA385D407D8681F80AE74340742FE69DF9385D40B5BF588407E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011965000	11520184772	11520184775	FOOTWAY	195.34	0	\N	\N	f	\N	\N	\N	0102000020E610000004000000DAC87553CA385D40A9E4524B29E74340ECB2A904D5385D40903AF0202CE74340F7B3B343D7385D40B243A10A24E74340BA8F920DDA385D40FE63213A04E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011966000	11520184671	11520181165	FOOTWAY	156.41	0	\N	\N	f	\N	\N	\N	0102000020E6100000040000002C8A0DCCC0385D40690A534ABEE7434085909845CD385D405B199EA8B6E743401FC594A3DB385D401E09EA4ABAE743404DE438A6DD385D408F20F01BBAE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011967000	11520184778	11520184779	FOOTWAY	66.93	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000B36AC658DC385D4038F8C264AAE743408F215BF1E8385D4089D00836AEE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011968000	11520184780	11520184781	FOOTWAY	33.17	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000642FCA2203395D4077764364A2E743401D9DA9C601395D40A232B4F0ABE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011968001	11520184781	11520184783	FOOTWAY	115.6	0	\N	\N	f	\N	\N	\N	0102000020E6100000030000001D9DA9C601395D40A232B4F0ABE743404FA1044713395D40ABB420EFB0E7434018963FDF16395D40305D2D1CADE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011969000	11520184781	11520184784	FOOTWAY	51.45	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000001D9DA9C601395D40A232B4F0ABE74340FED30D14F8385D40A49A481FA9E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011970000	11520184785	11520184786	FOOTWAY	148.28	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000006BF0BE2A17395D40324CB7369EE74340323A2009FB385D40C4C25AC697E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011971000	11520184787	11520184789	FOOTWAY	109.84	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000FA62EFC517395D4013F648DE94E74340ABC722F202395D408D24E6FE8FE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011971001	11520184789	11520184788	FOOTWAY	52	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000ABC722F202395D408D24E6FE8FE743407B939515F9385D40D50A2EB18DE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011972000	11520184789	11520184790	FOOTWAY	26.73	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000ABC722F202395D408D24E6FE8FE74340C23467D803395D4067C3503D88E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011972001	11520184790	11520184791	FOOTWAY	39.19	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000C23467D803395D4067C3503D88E7434011F28B5C01395D40B4B343577DE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011972002	11520184791	11520184797	FOOTWAY	264.75	0	\N	\N	f	\N	\N	\N	0102000020E61000000700000011F28B5C01395D40B4B343577DE74340D60A896A00395D4044296BE56FE7434030C9B72D00395D40791F477364E74340389ECF80FA385D403802A72D64E74340D3348353FA385D40DB029DA454E7434008B8D6CDFB385D40C7C1001D41E7434002542756FC385D402B4AAE0738E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011972003	11520184797	11520184798	FOOTWAY	260.1	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000002542756FC385D402B4AAE0738E74340164B917C25395D40E2E995B20CE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011973000	11520184797	11520184801	FOOTWAY	16.5	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000002542756FC385D402B4AAE0738E743402CF015DDFA385D40CEAF41BA33E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011974000	11520184802	11520184791	FOOTWAY	32.18	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000000E1C8645FB385D404A7952CB7BE7434011F28B5C01395D40B4B343577DE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011974001	11520184791	11520184804	FOOTWAY	124.39	0	\N	\N	f	\N	\N	\N	0102000020E61000000300000011F28B5C01395D40B4B343577DE743401739FA4E02395D409CB92CCB7CE7434088A4710319395D403586EFB380E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011975000	11520184805	11520184790	FOOTWAY	107.65	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000E2EF726C18395D40EFB490DB8AE74340C23467D803395D4067C3503D88E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011979000	11849776567	11520184868	FOOTWAY	7.49	0	\N	\N	f	\N	\N	\N	0102000020E6100000030000002F70D4650C385D403FF1AD5978E543402ACAA5F10B385D4045F69C4F78E543405407D4F60A385D402881CD3978E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011979001	11520184868	11520184844	FOOTWAY	68.88	0	\N	\N	f	\N	\N	\N	0102000020E6100000030000005407D4F60A385D402881CD3978E543409D66817607385D40ABA7A0EC77E543401F7EA3C2FD375D40E6351BD077E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011979002	11520184844	11520184858	FOOTWAY	145.78	0	\N	\N	f	\N	\N	\N	0102000020E6100000060000001F7EA3C2FD375D40E6351BD077E5434021A4B8F4F9375D40587B33C577E543408BD5308DF0375D40BD885BAA77E5434042CCCA9BE8375D40354F649C75E5434007729A4FE7375D402F4A75A675E54340DA0242EBE1375D406A3414D275E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011979003	11520184858	11520184822	FOOTWAY	29.23	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000DA0242EBE1375D406A3414D275E54340AD4ECE50DC375D403BDE89FE75E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011980000	11520262652	11520262712	FOOTWAY	230.02	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000075C8CD7003375D402D5BEB8B84E5434022F8849103375D40C9079854C8E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011980001	11520262712	2497281012	FOOTWAY	359.82	0	\N	\N	f	\N	\N	\N	0102000020E61000000300000022F8849103375D40C9079854C8E54340936BAFAA03375D4049B8358EFDE54340CE9A690C04375D405D9E735C32E64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011982000	11520184832	11520184850	FOOTWAY	123.4	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000E6E03E17B2375D4030DEEA94A2E5434001135DBCC4375D406B8313D1AFE54340C33357BCC7375D408896862BB1E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011982001	11520184850	11520184847	FOOTWAY	113.91	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000C33357BCC7375D408896862BB1E54340E87D88B2DC375D4041DFCC9EBAE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011982002	11520184847	11520184835	FOOTWAY	68.61	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000E87D88B2DC375D4041DFCC9EBAE54340A6F8533EDF375D40BECC66C4BBE5434083A1B371E9375D4009A0BD9FBFE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011982003	11520184835	11520184838	FOOTWAY	143.52	0	\N	\N	f	\N	\N	\N	0102000020E61000000400000083A1B371E9375D4009A0BD9FBFE54340C4769C47EA375D4031B7D672C2E54340D11F9A79F2375D40CC05D3D5C2E543406A62CB3C03385D40B73A4A6FC9E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011983000	11520184835	11520184848	FOOTWAY	47.17	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000083A1B371E9375D4009A0BD9FBFE54340EDAAF69FEB375D40759B2622B2E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011983001	11520184848	11520184841	FOOTWAY	104.84	0	\N	\N	f	\N	\N	\N	0102000020E610000004000000EDAAF69FEB375D40759B2622B2E54340F20B0ADEEB375D40C39ACAA2B0E54340D9C06735EE375D40AB63F08BA6E54340387BB141F0375D40D24E722C94E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011983002	11520184841	11520184843	FOOTWAY	52.35	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000387BB141F0375D40D24E722C94E54340F7240BF3F9375D409ACDE33098E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011983003	11520184843	11520184864	FOOTWAY	56.27	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000F7240BF3F9375D409ACDE33098E54340FE91335E04385D4074E558839CE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011983004	11520184864	11849776566	FOOTWAY	12.64	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000FE91335E04385D4074E558839CE543401AE725B506385D408C69A67B9DE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011984000	11520184843	11520184844	FOOTWAY	111.65	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000F7240BF3F9375D409ACDE33098E543401F7EA3C2FD375D40E6351BD077E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011985000	11520184841	11520184845	FOOTWAY	89.89	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000387BB141F0375D40D24E722C94E543409A339188DF375D40B7C370BF8DE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011985001	11520184845	11520184846	FOOTWAY	99.98	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000009A339188DF375D40B7C370BF8DE54340768E5C92DE375D409714692CABE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011985002	11520184846	11520184847	FOOTWAY	53.32	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000768E5C92DE375D409714692CABE54340E87D88B2DC375D4041DFCC9EBAE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011986000	11520184848	11520184846	FOOTWAY	72.05	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000EDAAF69FEB375D40759B2622B2E54340768E5C92DE375D409714692CABE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011986001	11520184846	11520184851	FOOTWAY	110.03	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000768E5C92DE375D409714692CABE543404B6AB290CA375D401F7931DEA0E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011986002	11520184851	11520184849	FOOTWAY	52.54	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000004B6AB290CA375D401F7931DEA0E543408BEE6A03C1375D40E06D39F29BE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011987000	11520184850	11520184851	FOOTWAY	57.25	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000C33357BCC7375D408896862BB1E543404B6AB290CA375D401F7931DEA0E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011988000	11520184845	11520184857	FOOTWAY	3.46	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000009A339188DF375D40B7C370BF8DE54340F36789DFDE375D40F351EBA28DE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011988001	11520184857	11520184856	FOOTWAY	329.94	0	\N	\N	f	\N	\N	\N	0102000020E610000006000000F36789DFDE375D40F351EBA28DE54340311FB52EDA375D406BB697D98CE54340FB9DDCA5C3375D407521567F84E5434042E84592C5375D40B6638FF579E5434008BAAC78D9375D40B8640BF780E543403953324AE1375D4058422DBC81E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011988002	11520184856	11520184857	FOOTWAY	42.31	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000003953324AE1375D4058422DBC81E54340F36789DFDE375D40F351EBA28DE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011989000	11520184856	11520184858	FOOTWAY	40.56	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000003953324AE1375D4058422DBC81E54340DA0242EBE1375D406A3414D275E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011993000	11520184864	11520184868	FOOTWAY	129.14	0	\N	\N	f	\N	\N	\N	0102000020E610000005000000FE91335E04385D4074E558839CE5434014DCFE4B08385D405E64027E8DE5434061318FA108385D406F788BD184E5434042716CE209385D40BE0DD6A480E543405407D4F60A385D402881CD3978E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240011994000	11520184832	11520184871	FOOTWAY	378.43	0	\N	\N	f	\N	\N	\N	0102000020E610000004000000E6E03E17B2375D4030DEEA94A2E54340E08DBBF7A6375D406232B0E99CE5434028CC20E376375D40AD58B21996E54340F3284B636A375D403157AB1B94E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240018662000	11547477476	11520262652	FOOTWAY	28.18	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000C0BA8509FE365D400AB31A5C84E5434075C8CD7003375D402D5BEB8B84E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240018674000	11520262712	11520262713	FOOTWAY	462.03	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000022F8849103375D40C9079854C8E543404E017A2B5C375D40BE5F1624C7E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902651000	11529628917	11500136024	FOOTWAY	407.73	0	\N	\N	f	\N	\N	\N	0102000020E6100000060000002CA0504F9F375D40FD6F80F4A8E843403082C64CA2375D401F09A0BD9FE843408CCE43B7A8375D40208D542987E84340F64D5079AA375D4094D0A79F81E84340CC6A7011CE375D4033BF3F4A91E84340CC9BC3B5DA375D401E3C6E5397E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902656000	11529628938	11529628917	FOOTWAY	53.56	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000A9B64027A9375D4018778368ADE84340EDE2EC8CA5375D40CCF91862ABE843402CA0504F9F375D40FD6F80F4A8E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902656001	11529628917	2681918054	FOOTWAY	493.16	0	\N	\N	f	\N	\N	\N	0102000020E6100000060000002CA0504F9F375D40FD6F80F4A8E84340000341808C375D4033DC25169DE843400EA9FD3188375D40AA8889BC9BE8434095A8CDEE7F375D4010B056ED9AE843409EDF41FD78375D4010B056ED9AE84340DEA1725D42375D405307793D98E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902656002	2681918054	11529628946	FOOTWAY	101.11	0	\N	\N	f	\N	\N	\N	0102000020E610000004000000DEA1725D42375D405307793D98E84340EE9EF29E39375D409AE1500999E84340DB94E12E31375D40C432ECE698E8434089CD6CFC2E375D409AE1500999E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902656003	11529628946	11821226069	FOOTWAY	53.79	0	\N	\N	f	\N	\N	\N	0102000020E61000000500000089CD6CFC2E375D409AE1500999E84340D18206512D375D409AE1500999E843409C16BCE82B375D409AE1500999E843405D0BC4FC26375D40ED8387C498E8434052F3B0AB24375D404D8CC0B398E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902659000	11529628967	11529628968	FOOTWAY	174.46	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000B0A07AB5ED375D40BF7BECD396E84340B50FC358F0375D403E4F4D9363E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902660000	11529629869	11529629870	FOOTWAY	70.36	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000C4F81F4F01385D403937B75384E84340DCCA5C2A00385D40E1A7BBFC98E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902661000	11529629878	11529629870	FOOTWAY	107.92	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000CC01CCC614385D40336C94F59BE84340DCCA5C2A00385D40E1A7BBFC98E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902661001	11529629870	11529628967	FOOTWAY	96.49	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000DCCA5C2A00385D40E1A7BBFC98E84340B0A07AB5ED375D40BF7BECD396E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902663000	11529629881	11529629882	FOOTWAY	202.4	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000007B1684F23E385D40A4ADA5DB6DE8434023AC7C853B385D40CD470845A9E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902664000	11529629888	11529629889	FOOTWAY	81.55	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000B3CAF1AF0A385D404E38054367E8434037DD578A09385D4095C2723A7FE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902665000	11529629890	11529629891	FOOTWAY	101.9	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000007E3672DD14385D409F84E3439AE8434057BB815D28385D40A43BE3569CE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902667000	11529629896	2497279674	FOOTWAY	210.03	0	\N	\N	f	\N	\N	\N	0102000020E6100000040000001A7CABBFEF375D40F16DB02605E8434062314514EE375D4023635A400DE84340F80AC160ED375D40D03F660C18E84340BAF1930FE6375D408B05741541E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902668000	11529629899	11529629901	FOOTWAY	70.04	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000CD391D6DC1375D404D04BBAB68E743404A75A675C0375D40904AB1A371E743407AE5D594BF375D406D91B41B7DE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902669000	11529629902	11529629904	FOOTWAY	32.27	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000F4119D0A5D375D404D39155FA3E74340DCE6D7205D375D401C446B459BE743408FA850DD5C375D4093F0CEEB99E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902669001	11529629904	11529629911	FOOTWAY	136.26	0	\N	\N	f	\N	\N	\N	0102000020E6100000080000008FA850DD5C375D4093F0CEEB99E7434042DDF6F35C375D40B9D8599995E74340F4119D0A5D375D409ED1562591E743408FA850DD5C375D40FEB1B5638FE743400CCA349A5C375D407BA587FC8EE743406D510BCA59375D4064D982948EE74340F4C308E151375D404C0D7E2C8EE743400A95C9BA49375D40C90050C58DE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902670000	11529629904	11529629912	FOOTWAY	40.79	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000008FA850DD5C375D4093F0CEEB99E74340C94FF40A55375D4052D32EA699E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902671000	11529629913	11529629902	FOOTWAY	102.29	0	\N	\N	f	\N	\N	\N	0102000020E6100000030000000A39A57249375D400C1C7519A3E74340A760E86C5C375D40FA96DEA3A3E74340F4119D0A5D375D404D39155FA3E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902671001	11529629902	11529629915	FOOTWAY	42.69	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000F4119D0A5D375D404D39155FA3E74340261E503665375D40E811482EA4E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902672000	11529629916	11500136039	FOOTWAY	34.99	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000087B3113E4A375D40DA8F149161E74340E6BB4A2D4A375D407BAAF9E06BE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902673000	11500136035	11529629918	FOOTWAY	25.39	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000025DA9FD513375D4034FDC863BCE74340FE277FF70E375D40ED647094BCE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902673001	11529629918	11529629921	FOOTWAY	60.23	0	\N	\N	f	\N	\N	\N	0102000020E610000004000000FE277FF70E375D40ED647094BCE74340AC014A430D375D40EE98BA2BBBE74340034CCFAA05375D40AF795567B5E7434051BEA08504375D407AC2B755B5E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902673002	11529629921	11529629922	FOOTWAY	8.22	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000051BEA08504375D407AC2B755B5E74340ABC722F202375D40BB833353B5E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902674000	11529629923	11529629924	FOOTWAY	8.15	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000001CF631D502375D4077CDF5C7C5E74340DA2E7E6404375D403CE3569CC5E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902674001	11529629924	11529629918	FOOTWAY	63.17	0	\N	\N	f	\N	\N	\N	0102000020E610000004000000DA2E7E6404375D403CE3569CC5E74340141049E306375D40133CCFE9C3E74340B24EF0A80C375D40CE739F77BEE74340FE277FF70E375D40ED647094BCE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902693000	11821207564	11529629994	FOOTWAY	95.56	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000A04BDD3A24375D40BB7D569929E843400E09298936375D408BC56F0A2BE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902693001	11529629994	11529629995	FOOTWAY	93.85	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000000E09298936375D408BC56F0A2BE84340764E588748375D40FB4C07FC2BE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902696000	11821207566	11529629999	FOOTWAY	66.12	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000B8E9CF7E24375D40102219726CE84340B115342D31375D40F23680C86CE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902696001	11529629999	11529630000	FOOTWAY	7.38	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000B115342D31375D40F23680C86CE843401C22139532375D4046D9B6836CE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902696002	11529630000	11529630001	FOOTWAY	92.32	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000001C22139532375D4046D9B6836CE843402AF1CA3F44375D4027E8E5666EE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902699000	11529630010	11520184708	FOOTWAY	118.71	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000ECE4C23783385D40BDD584FE53E74340F0D12C1A7C385D40257A19C572E74340CD295CEA7B385D40DC93D11275E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902700000	11520184736	11529630010	FOOTWAY	74.89	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000CA5356D375385D407AD10D034CE74340ECE4C23783385D40BDD584FE53E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902700001	11529630010	11520184741	FOOTWAY	49.35	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000ECE4C23783385D40BDD584FE53E743406BBCCF4C8B385D40A42B22D456E74340FAE648788C385D4009956E0157E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902701000	11529630013	11529630014	FOOTWAY	88.21	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000F83999138F385D4006802A6EDCE64340C50490357E385D40BA02C067DAE64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902702000	11529630015	11529630018	FOOTWAY	100.66	0	\N	\N	f	\N	\N	\N	0102000020E6100000040000008087FDF991385D402969B40BBCE6434019F55A1A89385D40B8E11C1ABBE64340877B760A83385D401E09EA4ABAE6434060819EBC7E385D40E232B8F7BAE64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902703000	11529630013	11529630019	FOOTWAY	42.98	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000F83999138F385D4006802A6EDCE6434063EA533390385D40E3022BE2CFE64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902703001	11529630019	11529630015	FOOTWAY	67.95	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000063EA533390385D40E3022BE2CFE643408087FDF991385D402969B40BBCE64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902704000	11529630019	11529630015	FOOTWAY	629.49	0	\N	\N	f	\N	\N	\N	0102000020E61000000600000063EA533390385D40E3022BE2CFE6434070FB2F21B0385D404D237722D2E64340D896A6ADB6385D40926E95719DE643402AB9799997385D403FD296299CE643408AE42B8194385D40504BBDB89EE643408087FDF991385D402969B40BBCE64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240902705000	11529630014	11529630026	FOOTWAY	175.36	0	\N	\N	f	\N	\N	\N	0102000020E610000004000000C50490357E385D40BA02C067DAE643409B2ED51668385D4033CF00CDD6E6434012A452EC68385D408D73E5FDC9E643406DE11EF065385D406941DE61C9E64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240903574000	11529635803	11529635806	FOOTWAY	147.84	0	\N	\N	f	\N	\N	\N	0102000020E610000004000000602D2DD9E7385D402B49433289E54340DB5CEB41F7385D402C7299E491E54340C8BA1347F9385D408B749A6093E543406460788002395D4012EAD8F797E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240903574001	11529635806	11529635810	FOOTWAY	151.35	0	\N	\N	f	\N	\N	\N	0102000020E6100000050000006460788002395D4012EAD8F797E54340482EA4680A395D40574277499CE543409AF5189B0C395D40C2B0B26C9CE54340B7C370BF0D395D409318A99C9BE54340927FC1C911395D4076E50EF681E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240903575000	11529635813	11529635806	FOOTWAY	90.23	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000A38515B806395D408A48032E7EE543406460788002395D4012EAD8F797E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240903576000	11529635810	11529635813	FOOTWAY	59.31	0	\N	\N	f	\N	\N	\N	0102000020E610000009000000927FC1C911395D4076E50EF681E543408D69013510395D40886AA56B81E543403A88E7B60E395D402FAF12E280E54340EDD632190E395D402FAF12E280E54340A098ABD50D395D402FAF12E280E54340058FCAA80D395D402FAF12E280E5434082CA53B10C395D404134A95780E5434013A8B4B409395D40663ED6427FE54340A38515B806395D408A48032E7EE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1240903576001	11529635813	11529635826	FOOTWAY	136.71	0	\N	\N	f	\N	\N	\N	0102000020E610000006000000A38515B806395D408A48032E7EE543408F47BAB0FF385D40E40F069E7BE54340E072ABD6F8385D4069FA91C778E543401070AD9BF7385D40103FFF3D78E54340A663CE33F6385D4022C495B377E54340F2EEC858ED385D400CD6EE0D74E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1241546172000	11520184841	11535950922	FOOTWAY	42.53	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000387BB141F0375D40D24E722C94E5434007F1DCD6F1375D4073710AE187E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1242618432000	11547477475	11547477476	FOOTWAY	172.32	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000A8058AB3FD365D403D5C1723B7E54340C0BA8509FE365D400AB31A5C84E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243660760000	11529628946	11529629999	FOOTWAY	150.6	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000089CD6CFC2E375D409AE1500999E84340B115342D31375D40F23680C86CE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243660761000	11529630000	11529629994	FOOTWAY	223.13	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000001C22139532375D4046D9B6836CE843400E09298936375D408BC56F0A2BE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243660762000	11559379061	11559379062	FOOTWAY	184.1	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000DBFCBFEA48375D40FE92F9EC25E84340F855140A6C375D407940D9942BE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243660765000	698659559	11559388769	FOOTWAY	225.9	0	\N	\N	f	\N	\N	\N	0102000020E610000004000000CF8F75278E385D4090F9DBF9D9E743407C04487E8E385D40E80423E5DDE7434045C82F7285385D40820F6FE70CE8434052DBE10A83385D40FF4701FD19E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243660766000	11559388769	11559379068	FOOTWAY	30.8	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000052DBE10A83385D40FF4701FD19E8434059CFFF6181385D40536FB2B222E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243661295000	11559397472	7644902106	FOOTWAY	310.6	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000D455CBE7A6385D405F9099B0A2E843407F4DD6A887385D407B432B4190E8434062B8DF466F385D406AAD1EE681E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243661295001	7644902106	7644902092	FOOTWAY	11.86	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000062B8DF466F385D406AAD1EE681E84340CE46F8286D385D401711209E80E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243661295002	7644902092	2497279606	FOOTWAY	156.65	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000CE46F8286D385D401711209E80E843401CD0D2156C385D404DE262FB7FE8434089867B1B51385D407F130A1170E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243661295003	2497279606	11529629881	FOOTWAY	94.96	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000089867B1B51385D407F130A1170E843407B1684F23E385D40A4ADA5DB6DE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243661295004	11529629881	2497279482	FOOTWAY	206.52	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000007B1684F23E385D40A4ADA5DB6DE8434095CB907417385D40BED3090D69E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243661295005	2497279482	11529629888	FOOTWAY	66.84	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000095CB907417385D40BED3090D69E84340B3CAF1AF0A385D404E38054367E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243661295006	11529629888	11529628968	FOOTWAY	137.88	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000B3CAF1AF0A385D404E38054367E84340B50FC358F0375D403E4F4D9363E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243661295007	11529628968	2497279684	FOOTWAY	73.15	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000B50FC358F0375D403E4F4D9363E84340E0A8705FE2375D402789809E61E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243661295008	2497279684	2497279674	FOOTWAY	112.07	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000E0A8705FE2375D402789809E61E84340BAF1930FE6375D408B05741541E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243661295009	2497279674	7927817530	FOOTWAY	42.18	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000BAF1930FE6375D408B05741541E843408281316CDE375D403AD109FC3CE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243661295010	7927817530	11500136030	FOOTWAY	265.4	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000008281316CDE375D403AD109FC3CE843407D981826AE375D4023B7CB2324E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243661295011	11500136030	3329455049	FOOTWAY	66.63	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000007D981826AE375D4023B7CB2324E843407D1F0E12A2375D409DEBA0B71DE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1243661296000	11559397473	11559397472	FOOTWAY	5.61	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000086B5E7E8A7385D409B046F48A3E84340D455CBE7A6385D405F9099B0A2E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272968876000	11821219795	3329455047	FOOTWAY	30.25	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000018CDCAF621375D4013865C0421E843406CCB25FA21375D40B2F8A81A18E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272968877000	11821219796	11821219795	FOOTWAY	14.03	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000EF4D1DF521375D40C9F5002725E8434018CDCAF621375D4013865C0421E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272968878000	11821219797	2681918004	FOOTWAY	45.34	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000162C7A4C49375D409CB11EAD20E84340875A892F49375D40CA260A3E17E843400BB20A4048375D408BB9B59613E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272968879000	2681918026	11821219797	FOOTWAY	11.25	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000CFF2E1FE48375D40298EA8F523E84340162C7A4C49375D409CB11EAD20E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272968880000	11821219798	2670266733	FOOTWAY	89.69	0	\N	\N	f	\N	\N	\N	0102000020E6100000050000008EB68542DF375D407E24DBAFF1E74340FF8B0C17DE375D4028DD4C3BEBE743404D405DEEDD375D40E534FA87E3E743402306CB22DE375D40FE82386AE0E74340A03B1CB8DE375D403EED4B91D7E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272968881000	11821219799	11821219798	FOOTWAY	14.94	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000002E94A707E0375D40D08657EDF5E743408EB68542DF375D407E24DBAFF1E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272968882000	11821219800	11985443874	FOOTWAY	49.97	0	\N	\N	f	\N	\N	\N	0102000020E6100000070000003EB2B96A1E385D408DADB195E1E74340E5AE6F711E385D4028A6C123E0E7434014C0DE0E1E385D40C4149B45DEE74340B0CFF7AE1C385D40FB05BB61DBE74340169BA0971B385D40A9836165D9E743406F8A7DB81A385D400F0D8B51D7E74340168733BF1A385D403A22DFA5D4E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272968883000	11821219801	11821219800	FOOTWAY	15.86	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000984572431D385D40FB84FDE8E5E743403EB2B96A1E385D408DADB195E1E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272968884000	698659555	11821219803	FOOTWAY	212.34	0	\N	\N	f	\N	\N	\N	0102000020E6100000050000009253E00962385D407A330F05D8E74340E00731E161385D405A3C0675DBE7434075125B8B60385D402FB1E88CDEE743402390018F5E385D406FDCBD37E1E743408631337D40385D40B16774ACF7E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272968885000	11821219803	11821219802	FOOTWAY	14.08	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000008631337D40385D40B16774ACF7E74340EC472F0F3E385D403340587CF9E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272968886000	11821219804	698659559	FOOTWAY	228.79	0	\N	\N	f	\N	\N	\N	0102000020E6100000050000003BA2E7BB80385D4034A37AC619E843402315C61682385D40852A903413E843400A57F61384385D401EF4119D0AE84340009013268C385D404D124BCADDE74340CF8F75278E385D4090F9DBF9D9E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272968887000	11821219805	11821219804	FOOTWAY	30.66	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000006C2CBC267F385D405F4B7E7A22E843403BA2E7BB80385D4034A37AC619E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272968888000	7644902117	11821219807	FOOTWAY	210.56	0	\N	\N	f	\N	\N	\N	0102000020E610000003000000D350FE49D7385D40C470BF8DDEE743403EA8305BD7385D40C7E58931FAE743403EA8305BD7385D40F1796A9A1CE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272968889000	11821219807	11821219806	FOOTWAY	14.08	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000003EA8305BD7385D40F1796A9A1CE843403EA8305BD7385D40FBE769C020E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272969195000	11529629992	11821207565	FOOTWAY	6.39	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000008F2EDBF321375D40C154336B29E8434035B22B2D23375D409D08878329E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272969196000	11821207565	11821207564	FOOTWAY	5.5	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000035B22B2D23375D409D08878329E84340A04BDD3A24375D40BB7D569929E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272969197000	11529629998	11821207567	FOOTWAY	8.09	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000083F6EAE321375D40DA6A7B606CE843404D501E7123375D406925636B6CE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272969198000	11821207567	11821207566	FOOTWAY	5.49	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000004D501E7123375D406925636B6CE84340B8E9CF7E24375D40102219726CE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272969199000	11821207568	11529628950	FOOTWAY	6.67	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000001DFA939D23375D407C105DAB98E8434095BD005622375D4017D522A298E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272969200000	11821226069	11821207568	FOOTWAY	5.5	0	\N	\N	f	\N	\N	\N	0102000020E61000000200000052F3B0AB24375D404D8CC0B398E843401DFA939D23375D407C105DAB98E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272969201000	11529628950	11529629998	FOOTWAY	150.28	0	\N	\N	f	\N	\N	\N	0102000020E61000000500000095BD005622375D4017D522A298E8434000FE295522375D404274AD6296E84340B332D06B22375D40E27327D87FE8434083F6EAE321375D403CB6AF4D74E8434083F6EAE321375D40DA6A7B606CE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272969201001	11529629998	11529629992	FOOTWAY	227.22	0	\N	\N	f	\N	\N	\N	0102000020E61000000300000083F6EAE321375D40DA6A7B606CE8434083F6EAE321375D40EE6591DC50E843408F2EDBF321375D40C154336B29E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1272969201002	11529629992	11821219796	FOOTWAY	14.48	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000008F2EDBF321375D40C154336B29E84340EF4D1DF521375D40C9F5002725E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1276278447000	11529635826	11529635803	FOOTWAY	77.26	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000F2EEC858ED385D400CD6EE0D74E54340602D2DD9E7385D402B49433289E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1276278447001	11529635803	2670266659	FOOTWAY	554.05	0	\N	\N	f	\N	\N	\N	0102000020E610000008000000602D2DD9E7385D402B49433289E543402092C60DE4385D40127A47D796E54340E1CBE957DF385D401B13622EA9E54340A0F60082DE385D40AE22ED90ACE54340B8697DDBDD385D40413278F3AFE54340B96C1915DD385D4056ECD401B5E54340EF71A609DB385D401CBE3BE8C8E543403C7606FCD0385D40AA189DE227E64340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1276347229000	11849776565	11520184842	FOOTWAY	13.97	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000F00280BE08385D408B7D13549EE5434071D8C7540B385D40A83462669FE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1276347230000	11849776566	11849776565	FOOTWAY	11	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000001AE725B506385D408C69A67B9DE54340F00280BE08385D408B7D13549EE54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1276347231000	11849776568	11849776567	FOOTWAY	11.1	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000B7C0D4850E385D40CED9A78878E543402F70D4650C385D403FF1AD5978E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1276347232000	11520184818	11849776568	FOOTWAY	8.39	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000009873DF2010385D40CE07BAAC78E54340B7C0D4850E385D40CED9A78878E54340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1292849517000	11985443860	7644902114	FOOTWAY	245.67	0	\N	\N	f	\N	\N	\N	0102000020E6100000030000009249FC40A8385D4045AF50B527E843405B5B785EAA385D404BB43FAB27E843408685A460D7385D40C8A7114427E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1292849518000	11985443861	11985443860	FOOTWAY	18.33	0	\N	\N	f	\N	\N	\N	0102000020E610000002000000BE4AE3BCA4385D409EE0ACD227E843409249FC40A8385D4045AF50B527E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1292849519000	1706706460	11985443913	FOOTWAY	46.66	0	\N	\N	f	\N	\N	\N	0102000020E6100000050000003FD296299C375D40BD97B1570EE84340CF92B6A79A375D40625AE55311E843401CEBE2369A375D4079341F2114E84340C3FEA14F9A375D40894BE9F417E84340B66455849B375D40B134F0A31AE84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1292858686000	2681918004	11500136037	FOOTWAY	40.23	0	\N	\N	f	\N	\N	\N	0102000020E6100000030000000BB20A4048375D408BB9B59613E84340F386455648375D40956C2BAC0AE843402E43D25D48375D401424B6BB07E84340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1292858686001	11500136037	11500136038	FOOTWAY	248.15	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000002E43D25D48375D401424B6BB07E843408127881549375D40F8205F9DBEE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1292858686002	11500136038	11529629913	FOOTWAY	93.39	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000008127881549375D40F8205F9DBEE743400A39A57249375D400C1C7519A3E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1292858686003	11529629913	11529629911	FOOTWAY	72.39	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000000A39A57249375D400C1C7519A3E743400A95C9BA49375D40C90050C58DE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1292858686004	11529629911	11500136039	FOOTWAY	115.03	0	\N	\N	f	\N	\N	\N	0102000020E6100000020000000A95C9BA49375D40C90050C58DE74340E6BB4A2D4A375D407BAAF9E06BE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1292858686005	11500136039	11500136035	FOOTWAY	548.92	0	\N	\N	f	\N	\N	\N	0102000020E610000005000000E6BB4A2D4A375D407BAAF9E06BE74340959D7E5017375D404150C9946AE74340C55565DF15375D406A11F6926BE743400D0863FA14375D40DFC5562B6EE7434025DA9FD513375D4034FDC863BCE74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
1292858687000	11985528103	11985443874	FOOTWAY	190.39	0	\N	\N	f	\N	\N	\N	0102000020E6100000090000001E9ECA0E16385D40C82EAC76A8E743406E5397E71C385D40957EC2D9ADE743409C6C037720385D407054B82FB1E743404ECC1F7821385D40DAA21694B3E743406CB7B82121385D400E4E44BFB6E74340036CF6F61D385D403DC1B45EC2E74340450598431C385D40E70CD649C7E743404C55DAE21A385D407E8571DCCEE74340168733BF1A385D403A22DFA5D4E74340	2026-12-15 14:54:00.116726+08	CAMPUS	OSM
\.


--
-- Data for Name: ped_node; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.ped_node (id, node_type, geom, zone) FROM stdin;
-2000001	STATION_HALL	0101000020E610000040DB6AD6192C5D40486DE2E47EED4340	HUAZHUANG
355783005	JUNCTION	0101000020E61000005125146C6D2C5D40C1F231699DED4340	HUAZHUANG
698659548	JUNCTION	0101000020E6100000A9503816EF375D406BA054562EE74340	CAMPUS
698659555	JUNCTION	0101000020E61000009253E00962385D407A330F05D8E74340	CAMPUS
698659559	JUNCTION	0101000020E6100000CF8F75278E385D4090F9DBF9D9E74340	CAMPUS
1706706460	JUNCTION	0101000020E61000003FD296299C375D40BD97B1570EE84340	CAMPUS
2497258328	JUNCTION	0101000020E6100000FAE6A331FF375D40987A27B04AE64340	CAMPUS
2497258410	JUNCTION	0101000020E61000001F227F7AFD375D40534B299E69E64340	CAMPUS
2497279415	JUNCTION	0101000020E61000001B41CF0B9C375D40D49409641BE74340	CAMPUS
2497279463	JUNCTION	0101000020E6100000B2B96A9EA3375D40BC53A63DCAE64340	CAMPUS
2497279482	JUNCTION	0101000020E610000095CB907417385D40BED3090D69E84340	CAMPUS
2497279488	JUNCTION	0101000020E61000008A82CFC595375D407674B7465FE74340	CAMPUS
2497279503	JUNCTION	0101000020E610000027254E3885375D40C62D8B2E14E84340	CAMPUS
2497279578	JUNCTION	0101000020E61000004C8E3BA503375D404AF48D4358E74340	CAMPUS
2497279606	JUNCTION	0101000020E610000089867B1B51385D407F130A1170E84340	CAMPUS
2497279674	JUNCTION	0101000020E6100000BAF1930FE6375D408B05741541E84340	CAMPUS
2497279678	JUNCTION	0101000020E61000001628733D1B385D407A15BE631DE84340	CAMPUS
2497279684	JUNCTION	0101000020E6100000E0A8705FE2375D402789809E61E84340	CAMPUS
2497280994	JUNCTION	0101000020E61000006F8F94E304375D406A3A96D28EE64340	CAMPUS
2497280996	JUNCTION	0101000020E61000008D1E094504375D40246FCA260AE74340	CAMPUS
2497281006	JUNCTION	0101000020E6100000517CC6CF90375D4005453D8E30E64340	CAMPUS
2497281009	JUNCTION	0101000020E610000015A353FC04375D4048E7B287ACE64340	CAMPUS
2497281012	JUNCTION	0101000020E6100000CE9A690C04375D405D9E735C32E64340	CAMPUS
2497302352	JUNCTION	0101000020E6100000B50C82D863385D40AF9A4242EFE64340	CAMPUS
2497302359	JUNCTION	0101000020E6100000FACACD812F385D4075EA2521ECE64340	CAMPUS
2497302373	JUNCTION	0101000020E6100000234E82925D385D405EAD24C33BE74340	CAMPUS
2497302406	JUNCTION	0101000020E6100000BAF0283AB7385D400BFB2C85F6E64340	CAMPUS
2497302424	JUNCTION	0101000020E6100000AA32E77434385D40A848CF3EA0E64340	CAMPUS
2497302472	JUNCTION	0101000020E6100000794375CE2A385D4056174BEC35E74340	CAMPUS
2497302476	JUNCTION	0101000020E6100000C493DDCCE8375D406D74CE4F71E74340	CAMPUS
2497302487	JUNCTION	0101000020E61000007BC84A8226385D4093A751ED78E74340	CAMPUS
2497302531	JUNCTION	0101000020E6100000A1EB0C9D68385D40112C58F498E64340	CAMPUS
2497302541	JUNCTION	0101000020E610000043311E4A59385D40A6F919CD80E74340	CAMPUS
2497302552	JUNCTION	0101000020E6100000F376DF8CF5375D40FC28D9A0E5E64340	CAMPUS
2639253615	JUNCTION	0101000020E61000007A7077D66E2C5D4044B7A8609EED4340	HUAZHUANG
2670266659	JUNCTION	0101000020E61000003C7606FCD0385D40AA189DE227E64340	CAMPUS
2670266664	JUNCTION	0101000020E6100000EA9A24F1CD385D4071218FE046E64340	CAMPUS
2670266733	JUNCTION	0101000020E6100000A03B1CB8DE375D403EED4B91D7E74340	CAMPUS
2681918004	JUNCTION	0101000020E61000000BB20A4048375D408BB9B59613E84340	CAMPUS
2681918013	JUNCTION	0101000020E610000016F1E72510385D404391EEE714E84340	CAMPUS
2681918020	JUNCTION	0101000020E6100000B1E6B63302375D401790076C18E84340	CAMPUS
2681918023	JUNCTION	0101000020E6100000E6AE25E403375D405F56725F18E84340	CAMPUS
2681918026	JUNCTION	0101000020E6100000CFF2E1FE48375D40298EA8F523E84340	CAMPUS
2681918035	JUNCTION	0101000020E6100000C26279FC03385D40C634D3BD4EE84340	CAMPUS
2681918038	JUNCTION	0101000020E610000029B6DD5F18385D400981012956E84340	CAMPUS
2681918054	JUNCTION	0101000020E6100000DEA1725D42375D405307793D98E84340	CAMPUS
3329427978	JUNCTION	0101000020E6100000D4484BE56D2C5D40FECE9B2F9BED4340	HUAZHUANG
3329427980	JUNCTION	0101000020E61000008B4E965A6F2C5D40752D10F39BED4340	HUAZHUANG
3329455000	JUNCTION	0101000020E6100000AB21718FA5375D40ACE1C73D02E74340	CAMPUS
3329455006	JUNCTION	0101000020E61000005A47551344375D40B2B0F1AA18E74340	CAMPUS
3329455010	JUNCTION	0101000020E6100000C946D6D0BC375D40D01ACDDB22E74340	CAMPUS
3329455030	JUNCTION	0101000020E61000006552431B00385D407DEDF4DE73E74340	CAMPUS
3329455032	JUNCTION	0101000020E6100000AF04F7A8E4375D4021FB6A589DE74340	CAMPUS
3329455033	JUNCTION	0101000020E6100000BC6B1A25F9375D40F44F70B1A2E74340	CAMPUS
3329455047	JUNCTION	0101000020E61000006CCB25FA21375D40B2F8A81A18E84340	CAMPUS
3329455048	JUNCTION	0101000020E6100000211510A49C375D40E647B2FD1AE84340	CAMPUS
3329455049	JUNCTION	0101000020E61000007D1F0E12A2375D409DEBA0B71DE84340	CAMPUS
3985943537	JUNCTION	0101000020E610000037B68DF5432C5D40FAB5F5D37FED4340	HUAZHUANG
5271313044	JUNCTION	0101000020E6100000758AFAC93D2C5D40923C7C3E6FED4340	HUAZHUANG
5271313046	JUNCTION	0101000020E6100000D6A13FD9392C5D40198AE02472ED4340	HUAZHUANG
6585666660	JUNCTION	0101000020E61000004C4F58E201375D4084D95FD108E74340	CAMPUS
6585666662	JUNCTION	0101000020E61000004E67823C16375D40E1CFF0660DE74340	CAMPUS
7644902092	JUNCTION	0101000020E6100000CE46F8286D385D401711209E80E84340	CAMPUS
7644902095	JUNCTION	0101000020E61000009624CFF57D385D40C240C69228E84340	CAMPUS
7644902101	JUNCTION	0101000020E6100000AC74D25680385D4015110F7228E84340	CAMPUS
7644902106	JUNCTION	0101000020E610000062B8DF466F385D406AAD1EE681E84340	CAMPUS
7644902112	JUNCTION	0101000020E6100000C782C2A04C385D403E1AF3DF28E84340	CAMPUS
7644902114	JUNCTION	0101000020E61000008685A460D7385D40C8A7114427E84340	CAMPUS
7644902115	JUNCTION	0101000020E6100000A3073E06AB385D402E1A321EA5E84340	CAMPUS
7644902117	JUNCTION	0101000020E6100000D350FE49D7385D40C470BF8DDEE74340	CAMPUS
7644902122	JUNCTION	0101000020E6100000E8A221E3D1385D4085A97702ABE84340	CAMPUS
7927817530	JUNCTION	0101000020E61000008281316CDE375D403AD109FC3CE84340	CAMPUS
8083572773	JUNCTION	0101000020E610000031E6536CF12B5D40C727092EFBEC4340	HUAZHUANG
8498012763	JUNCTION	0101000020E610000050E449D2352C5D40D41A39C1EDED4340	HUAZHUANG
9039109136	METRO_ENTRANCE	0101000020E610000031ED9BFB2B2C5D40946F1173A4ED4340	HUAZHUANG
9039109137	METRO_ENTRANCE	0101000020E6100000145E82531F2C5D40C9207711A6ED4340	HUAZHUANG
9039109138	METRO_ENTRANCE	0101000020E61000001831A2A30B2C5D40018750A566ED4340	HUAZHUANG
9039109139	METRO_ENTRANCE	0101000020E61000004BEDA06D102C5D405D6276604AED4340	HUAZHUANG
10216220484	JUNCTION	0101000020E610000052E053EFDF2B5D40745314F93FED4340	HUAZHUANG
10216220503	JUNCTION	0101000020E61000008CD0741BF92B5D401F1494A295ED4340	HUAZHUANG
10216220517	JUNCTION	0101000020E610000025C4A6DFCF2B5D40152642D94AED4340	HUAZHUANG
10216220638	JUNCTION	0101000020E6100000FF3C0D18242C5D40B4F4577ECFED4340	HUAZHUANG
10216220639	JUNCTION	0101000020E6100000BD474783252C5D403130E186CEED4340	HUAZHUANG
10216220640	JUNCTION	0101000020E6100000A7FADF5B222C5D40633CEF6BC9ED4340	HUAZHUANG
10216220641	JUNCTION	0101000020E6100000FAADE7B5232C5D40C935AA78C8ED4340	HUAZHUANG
10216220642	JUNCTION	0101000020E6100000203A4E1B1F2C5D402D9386BFCBED4340	HUAZHUANG
10216220643	JUNCTION	0101000020E6100000A3F08FAD1D2C5D408BDD3EABCCED4340	HUAZHUANG
10216220644	JUNCTION	0101000020E610000000153367222C5D40C2B7FAFBD6ED4340	HUAZHUANG
10216220645	JUNCTION	0101000020E61000004826F103212C5D408C42DCE6D7ED4340	HUAZHUANG
10216220655	JUNCTION	0101000020E6100000E55E6056282C5D4050B46103D8ED4340	HUAZHUANG
10216220656	JUNCTION	0101000020E61000003082C64C222C5D40D19A7A38DCED4340	HUAZHUANG
10216220657	JUNCTION	0101000020E6100000AD7598E5212C5D40FCFF3861C2ED4340	HUAZHUANG
10216221192	JUNCTION	0101000020E61000007AF02433282C5D4007A6892DF3ED4340	HUAZHUANG
10216221193	JUNCTION	0101000020E6100000A47213B5342C5D40D987067305EE4340	HUAZHUANG
10216221194	JUNCTION	0101000020E61000000C395BE52E2C5D40F0DFBC38F1ED4340	HUAZHUANG
10216221231	JUNCTION	0101000020E6100000A14B38F4162C5D40D76A0F7BA1ED4340	HUAZHUANG
10216221234	JUNCTION	0101000020E61000008C86E7001C2C5D4044E10E2FE3ED4340	HUAZHUANG
10216221235	JUNCTION	0101000020E6100000D17F6A172E2C5D40A36E0CA606EE4340	HUAZHUANG
10240135111	JUNCTION	0101000020E610000034886AA5EB2B5D40783CD285FDEC4340	HUAZHUANG
10240135116	JUNCTION	0101000020E61000004DB791570C2C5D40DB1F837060ED4340	HUAZHUANG
10240135117	JUNCTION	0101000020E61000001690ACB2252C5D40B60EB33CB4ED4340	HUAZHUANG
10240135123	JUNCTION	0101000020E6100000C2BF081A332C5D400EFF9F79EFED4340	HUAZHUANG
10240135127	JUNCTION	0101000020E610000051C9EF23ED2B5D4016FFD2FDF7EC4340	HUAZHUANG
10240135131	JUNCTION	0101000020E610000046894CAF032C5D404AE5924F34ED4340	HUAZHUANG
10240135135	JUNCTION	0101000020E6100000C27174F0272C5D4069914836B2ED4340	HUAZHUANG
10240135146	JUNCTION	0101000020E6100000B6700FF8322C5D40BCE9961DE2ED4340	HUAZHUANG
10240135148	JUNCTION	0101000020E6100000FCCEE5BC352C5D404B62FF2BE1ED4340	HUAZHUANG
10240135149	JUNCTION	0101000020E6100000D1CDFE40392C5D4068C06A76EEED4340	HUAZHUANG
10240135156	JUNCTION	0101000020E6100000539275383A2C5D400142356FE6ED4340	HUAZHUANG
10240135166	JUNCTION	0101000020E61000008C01C8BF052C5D409327FF4932ED4340	HUAZHUANG
10240135170	JUNCTION	0101000020E6100000955DD5FEF32B5D407401D479F9EC4340	HUAZHUANG
10701234761	JUNCTION	0101000020E61000009FA7A6C9312C5D40A58E441E77ED4340	HUAZHUANG
10701234771	JUNCTION	0101000020E6100000E025DD3B0F2C5D40ED2296DE48ED4340	HUAZHUANG
10701234772	JUNCTION	0101000020E61000003A2CC36E0E2C5D4063DD2EEA49ED4340	HUAZHUANG
10701234778	JUNCTION	0101000020E6100000DDEBA4BE2C2C5D40B12C3D3F31ED4340	HUAZHUANG
11500136024	JUNCTION	0101000020E6100000CC9BC3B5DA375D401E3C6E5397E84340	CAMPUS
11500136030	JUNCTION	0101000020E61000007D981826AE375D4023B7CB2324E84340	CAMPUS
11500136033	JUNCTION	0101000020E61000000B6F206E98375D4088CE7C186BE84340	CAMPUS
11500136034	JUNCTION	0101000020E6100000B8C9A8328C375D40A3BA6F6BC1E74340	CAMPUS
11500136035	JUNCTION	0101000020E610000025DA9FD513375D4034FDC863BCE74340	CAMPUS
11500136037	JUNCTION	0101000020E61000002E43D25D48375D401424B6BB07E84340	CAMPUS
11500136038	JUNCTION	0101000020E61000008127881549375D40F8205F9DBEE74340	CAMPUS
11500136039	JUNCTION	0101000020E6100000E6BB4A2D4A375D407BAAF9E06BE74340	CAMPUS
11500136043	JUNCTION	0101000020E61000008DCAF21A60375D40E525FF93BFE74340	CAMPUS
11500136044	JUNCTION	0101000020E6100000C50666E05B375D409CB9D1110AE84340	CAMPUS
11500136045	JUNCTION	0101000020E6100000859C52B964375D409E8DA6C4BFE74340	CAMPUS
11500136046	JUNCTION	0101000020E610000090FC1C7A66375D40E84F768E5CE74340	CAMPUS
11500136048	JUNCTION	0101000020E6100000A4DA4C2ABF375D4016F142DF82E74340	CAMPUS
11500136050	JUNCTION	0101000020E610000064B14D2A9A375D40DDB243FCC3E74340	CAMPUS
11500136051	JUNCTION	0101000020E6100000E380A7DAB8375D407E062F55C4E74340	CAMPUS
11500136062	JUNCTION	0101000020E6100000E9ED748CD0375D40DA5ABADD26E74340	CAMPUS
11520137241	JUNCTION	0101000020E6100000DB15FA6019395D4086D2CDB4B3E74340	CAMPUS
11520137255	JUNCTION	0101000020E61000006ABFB51325395D40131736B9CEE74340	CAMPUS
11520137258	JUNCTION	0101000020E61000006CB41CE821395D40405E59B3DFE74340	CAMPUS
11520137259	JUNCTION	0101000020E6100000D636C5E322395D403755F7C8E6E74340	CAMPUS
11520137260	JUNCTION	0101000020E610000046FAA35E26395D4045042D6EEDE74340	CAMPUS
11520137267	JUNCTION	0101000020E6100000D64A32BC23395D4010316F1F03E84340	CAMPUS
11520181148	JUNCTION	0101000020E6100000BE44060319395D403BFB6FCA81E74340	CAMPUS
11520181149	JUNCTION	0101000020E610000035BD1F1219395D405A0B58175CE74340	CAMPUS
11520181152	JUNCTION	0101000020E61000004AAD9C62FA385D40ED5A8CCB02E74340	CAMPUS
11520181153	JUNCTION	0101000020E6100000742FE69DF9385D40B5BF588407E74340	CAMPUS
11520181155	JUNCTION	0101000020E6100000A946544DB5385D40B8F1DD9C00E74340	CAMPUS
11520181158	JUNCTION	0101000020E6100000204F8182C1385D4077B00FFCB9E64340	CAMPUS
11520181159	JUNCTION	0101000020E6100000837A449616395D4093D96A20A7E74340	CAMPUS
11520181163	JUNCTION	0101000020E610000000EE68D2DC385D4002AE75F39EE74340	CAMPUS
11520181165	JUNCTION	0101000020E61000004DE438A6DD385D408F20F01BBAE74340	CAMPUS
11520184671	JUNCTION	0101000020E61000002C8A0DCCC0385D40690A534ABEE74340	CAMPUS
11520184673	JUNCTION	0101000020E6100000D72E127FB9385D40544B8457DCE74340	CAMPUS
11520184674	JUNCTION	0101000020E6100000B2D6506AAF385D40C50666E0DBE74340	CAMPUS
11520184675	JUNCTION	0101000020E6100000390A1005B3385D4084AFF902C4E74340	CAMPUS
11520184676	JUNCTION	0101000020E61000009B38B9DFA1385D401C3FF960BEE74340	CAMPUS
11520184691	JUNCTION	0101000020E6100000E4E83B09B6385D405F51007B3BE74340	CAMPUS
11520184692	JUNCTION	0101000020E61000000D00B095AB385D40DAB91FA633E74340	CAMPUS
11520184693	JUNCTION	0101000020E6100000AC504942C7385D4029AECF413CE74340	CAMPUS
11520184695	JUNCTION	0101000020E61000009648580AB7385D4016F5EE343EE74340	CAMPUS
11520184705	JUNCTION	0101000020E6100000CF36925F9A385D4090172D9B94E74340	CAMPUS
11520184706	JUNCTION	0101000020E6100000569BFF579D385D4069311DDF83E74340	CAMPUS
11520184707	JUNCTION	0101000020E61000002513A6DE89385D40CD15EF117BE74340	CAMPUS
11520184708	JUNCTION	0101000020E6100000CD295CEA7B385D40DC93D11275E74340	CAMPUS
11520184718	JUNCTION	0101000020E6100000274A42226D385D403B7881EDBBE74340	CAMPUS
11520184721	JUNCTION	0101000020E6100000CEA21C716D385D4020E80D9CD8E74340	CAMPUS
11520184731	JUNCTION	0101000020E61000000DBCFF345A385D405AFE32CE95E74340	CAMPUS
11520184736	JUNCTION	0101000020E6100000CA5356D375385D407AD10D034CE74340	CAMPUS
11520184741	JUNCTION	0101000020E6100000FAE648788C385D4009956E0157E74340	CAMPUS
11520184743	JUNCTION	0101000020E6100000C64DB27AAC385D40715D8CDC2EE74340	CAMPUS
11520184744	JUNCTION	0101000020E61000000B42791FC7385D405E9555229AE74340	CAMPUS
11520184746	JUNCTION	0101000020E6100000F55EC65EB9385D40472BAD7598E74340	CAMPUS
11520184747	JUNCTION	0101000020E61000004158D7B2C6385D40985F178F9CE74340	CAMPUS
11520184748	JUNCTION	0101000020E6100000D93D1E9FB5385D40E07B24CA83E74340	CAMPUS
11520184749	JUNCTION	0101000020E6100000E18B4006BC385D40EBC1493F86E74340	CAMPUS
11520184750	JUNCTION	0101000020E6100000708E84C7C8385D409B2CFF6B8AE74340	CAMPUS
11520184751	JUNCTION	0101000020E61000004671D8C7D4385D400BDC700E8DE74340	CAMPUS
11520184752	JUNCTION	0101000020E610000075DE6BADD4385D4051853FC39BE74340	CAMPUS
11520184756	JUNCTION	0101000020E6100000279AACF6D5385D40D49E927362E74340	CAMPUS
11520184763	JUNCTION	0101000020E6100000792DD791D9385D408A671A5E5AE74340	CAMPUS
11520184772	JUNCTION	0101000020E6100000DAC87553CA385D40A9E4524B29E74340	CAMPUS
11520184775	JUNCTION	0101000020E6100000BA8F920DDA385D40FE63213A04E74340	CAMPUS
11520184778	JUNCTION	0101000020E6100000B36AC658DC385D4038F8C264AAE74340	CAMPUS
11520184779	JUNCTION	0101000020E61000008F215BF1E8385D4089D00836AEE74340	CAMPUS
11520184780	JUNCTION	0101000020E6100000642FCA2203395D4077764364A2E74340	CAMPUS
11520184781	JUNCTION	0101000020E61000001D9DA9C601395D40A232B4F0ABE74340	CAMPUS
11520184783	JUNCTION	0101000020E610000018963FDF16395D40305D2D1CADE74340	CAMPUS
11520184784	JUNCTION	0101000020E6100000FED30D14F8385D40A49A481FA9E74340	CAMPUS
11520184785	JUNCTION	0101000020E61000006BF0BE2A17395D40324CB7369EE74340	CAMPUS
11520184786	JUNCTION	0101000020E6100000323A2009FB385D40C4C25AC697E74340	CAMPUS
11520184787	JUNCTION	0101000020E6100000FA62EFC517395D4013F648DE94E74340	CAMPUS
11520184788	JUNCTION	0101000020E61000007B939515F9385D40D50A2EB18DE74340	CAMPUS
11520184789	JUNCTION	0101000020E6100000ABC722F202395D408D24E6FE8FE74340	CAMPUS
11520184790	JUNCTION	0101000020E6100000C23467D803395D4067C3503D88E74340	CAMPUS
11520184791	JUNCTION	0101000020E610000011F28B5C01395D40B4B343577DE74340	CAMPUS
11520184797	JUNCTION	0101000020E610000002542756FC385D402B4AAE0738E74340	CAMPUS
11520184798	JUNCTION	0101000020E6100000164B917C25395D40E2E995B20CE74340	CAMPUS
11520184801	JUNCTION	0101000020E61000002CF015DDFA385D40CEAF41BA33E74340	CAMPUS
11520184802	JUNCTION	0101000020E61000000E1C8645FB385D404A7952CB7BE74340	CAMPUS
11520184804	JUNCTION	0101000020E610000088A4710319395D403586EFB380E74340	CAMPUS
11520184805	JUNCTION	0101000020E6100000E2EF726C18395D40EFB490DB8AE74340	CAMPUS
11520184818	JUNCTION	0101000020E61000009873DF2010385D40CE07BAAC78E54340	CAMPUS
11520184822	JUNCTION	0101000020E6100000AD4ECE50DC375D403BDE89FE75E54340	CAMPUS
11520184832	JUNCTION	0101000020E6100000E6E03E17B2375D4030DEEA94A2E54340	CAMPUS
11520184835	JUNCTION	0101000020E610000083A1B371E9375D4009A0BD9FBFE54340	CAMPUS
11520184838	JUNCTION	0101000020E61000006A62CB3C03385D40B73A4A6FC9E54340	CAMPUS
11520184841	JUNCTION	0101000020E6100000387BB141F0375D40D24E722C94E54340	CAMPUS
11520184842	JUNCTION	0101000020E610000071D8C7540B385D40A83462669FE54340	CAMPUS
11520184843	JUNCTION	0101000020E6100000F7240BF3F9375D409ACDE33098E54340	CAMPUS
11520184844	JUNCTION	0101000020E61000001F7EA3C2FD375D40E6351BD077E54340	CAMPUS
11520184845	JUNCTION	0101000020E61000009A339188DF375D40B7C370BF8DE54340	CAMPUS
11520184846	JUNCTION	0101000020E6100000768E5C92DE375D409714692CABE54340	CAMPUS
11520184847	JUNCTION	0101000020E6100000E87D88B2DC375D4041DFCC9EBAE54340	CAMPUS
11520184848	JUNCTION	0101000020E6100000EDAAF69FEB375D40759B2622B2E54340	CAMPUS
11520184849	JUNCTION	0101000020E61000008BEE6A03C1375D40E06D39F29BE54340	CAMPUS
11520184850	JUNCTION	0101000020E6100000C33357BCC7375D408896862BB1E54340	CAMPUS
11520184851	JUNCTION	0101000020E61000004B6AB290CA375D401F7931DEA0E54340	CAMPUS
11520184856	JUNCTION	0101000020E61000003953324AE1375D4058422DBC81E54340	CAMPUS
11520184857	JUNCTION	0101000020E6100000F36789DFDE375D40F351EBA28DE54340	CAMPUS
11520184858	JUNCTION	0101000020E6100000DA0242EBE1375D406A3414D275E54340	CAMPUS
11520184864	JUNCTION	0101000020E6100000FE91335E04385D4074E558839CE54340	CAMPUS
11520184868	JUNCTION	0101000020E61000005407D4F60A385D402881CD3978E54340	CAMPUS
11520184871	JUNCTION	0101000020E6100000F3284B636A375D403157AB1B94E54340	CAMPUS
11520262652	JUNCTION	0101000020E610000075C8CD7003375D402D5BEB8B84E54340	CAMPUS
11520262712	JUNCTION	0101000020E610000022F8849103375D40C9079854C8E54340	CAMPUS
11520262713	JUNCTION	0101000020E61000004E017A2B5C375D40BE5F1624C7E54340	CAMPUS
11529628917	JUNCTION	0101000020E61000002CA0504F9F375D40FD6F80F4A8E84340	CAMPUS
11529628938	JUNCTION	0101000020E6100000A9B64027A9375D4018778368ADE84340	CAMPUS
11529628946	JUNCTION	0101000020E610000089CD6CFC2E375D409AE1500999E84340	CAMPUS
11529628950	JUNCTION	0101000020E610000095BD005622375D4017D522A298E84340	CAMPUS
11529628967	JUNCTION	0101000020E6100000B0A07AB5ED375D40BF7BECD396E84340	CAMPUS
11529628968	JUNCTION	0101000020E6100000B50FC358F0375D403E4F4D9363E84340	CAMPUS
11529629869	JUNCTION	0101000020E6100000C4F81F4F01385D403937B75384E84340	CAMPUS
11529629870	JUNCTION	0101000020E6100000DCCA5C2A00385D40E1A7BBFC98E84340	CAMPUS
11529629878	JUNCTION	0101000020E6100000CC01CCC614385D40336C94F59BE84340	CAMPUS
11529629881	JUNCTION	0101000020E61000007B1684F23E385D40A4ADA5DB6DE84340	CAMPUS
11529629882	JUNCTION	0101000020E610000023AC7C853B385D40CD470845A9E84340	CAMPUS
11529629888	JUNCTION	0101000020E6100000B3CAF1AF0A385D404E38054367E84340	CAMPUS
11529629889	JUNCTION	0101000020E610000037DD578A09385D4095C2723A7FE84340	CAMPUS
11529629890	JUNCTION	0101000020E61000007E3672DD14385D409F84E3439AE84340	CAMPUS
11529629891	JUNCTION	0101000020E610000057BB815D28385D40A43BE3569CE84340	CAMPUS
11529629896	JUNCTION	0101000020E61000001A7CABBFEF375D40F16DB02605E84340	CAMPUS
11529629899	JUNCTION	0101000020E6100000CD391D6DC1375D404D04BBAB68E74340	CAMPUS
11529629901	JUNCTION	0101000020E61000007AE5D594BF375D406D91B41B7DE74340	CAMPUS
11529629902	JUNCTION	0101000020E6100000F4119D0A5D375D404D39155FA3E74340	CAMPUS
11529629904	JUNCTION	0101000020E61000008FA850DD5C375D4093F0CEEB99E74340	CAMPUS
11529629911	JUNCTION	0101000020E61000000A95C9BA49375D40C90050C58DE74340	CAMPUS
11529629912	JUNCTION	0101000020E6100000C94FF40A55375D4052D32EA699E74340	CAMPUS
11529629913	JUNCTION	0101000020E61000000A39A57249375D400C1C7519A3E74340	CAMPUS
11529629915	JUNCTION	0101000020E6100000261E503665375D40E811482EA4E74340	CAMPUS
11529629916	JUNCTION	0101000020E610000087B3113E4A375D40DA8F149161E74340	CAMPUS
11529629918	JUNCTION	0101000020E6100000FE277FF70E375D40ED647094BCE74340	CAMPUS
11529629921	JUNCTION	0101000020E610000051BEA08504375D407AC2B755B5E74340	CAMPUS
11529629922	JUNCTION	0101000020E6100000ABC722F202375D40BB833353B5E74340	CAMPUS
11529629923	JUNCTION	0101000020E61000001CF631D502375D4077CDF5C7C5E74340	CAMPUS
11529629924	JUNCTION	0101000020E6100000DA2E7E6404375D403CE3569CC5E74340	CAMPUS
11529629992	JUNCTION	0101000020E61000008F2EDBF321375D40C154336B29E84340	CAMPUS
11529629994	JUNCTION	0101000020E61000000E09298936375D408BC56F0A2BE84340	CAMPUS
11529629995	JUNCTION	0101000020E6100000764E588748375D40FB4C07FC2BE84340	CAMPUS
11529629998	JUNCTION	0101000020E610000083F6EAE321375D40DA6A7B606CE84340	CAMPUS
11529629999	JUNCTION	0101000020E6100000B115342D31375D40F23680C86CE84340	CAMPUS
11529630000	JUNCTION	0101000020E61000001C22139532375D4046D9B6836CE84340	CAMPUS
11529630001	JUNCTION	0101000020E61000002AF1CA3F44375D4027E8E5666EE84340	CAMPUS
11529630010	JUNCTION	0101000020E6100000ECE4C23783385D40BDD584FE53E74340	CAMPUS
11529630013	JUNCTION	0101000020E6100000F83999138F385D4006802A6EDCE64340	CAMPUS
11529630014	JUNCTION	0101000020E6100000C50490357E385D40BA02C067DAE64340	CAMPUS
11529630015	JUNCTION	0101000020E61000008087FDF991385D402969B40BBCE64340	CAMPUS
11529630018	JUNCTION	0101000020E610000060819EBC7E385D40E232B8F7BAE64340	CAMPUS
11529630019	JUNCTION	0101000020E610000063EA533390385D40E3022BE2CFE64340	CAMPUS
11529630026	JUNCTION	0101000020E61000006DE11EF065385D406941DE61C9E64340	CAMPUS
11529635803	JUNCTION	0101000020E6100000602D2DD9E7385D402B49433289E54340	CAMPUS
11529635806	JUNCTION	0101000020E61000006460788002395D4012EAD8F797E54340	CAMPUS
11529635810	JUNCTION	0101000020E6100000927FC1C911395D4076E50EF681E54340	CAMPUS
11529635813	JUNCTION	0101000020E6100000A38515B806395D408A48032E7EE54340	CAMPUS
11529635826	JUNCTION	0101000020E6100000F2EEC858ED385D400CD6EE0D74E54340	CAMPUS
11535950922	JUNCTION	0101000020E610000007F1DCD6F1375D4073710AE187E54340	CAMPUS
11547477475	JUNCTION	0101000020E6100000A8058AB3FD365D403D5C1723B7E54340	CAMPUS
11547477476	JUNCTION	0101000020E6100000C0BA8509FE365D400AB31A5C84E54340	CAMPUS
11559379061	JUNCTION	0101000020E6100000DBFCBFEA48375D40FE92F9EC25E84340	CAMPUS
11559379062	JUNCTION	0101000020E6100000F855140A6C375D407940D9942BE84340	CAMPUS
11559379068	JUNCTION	0101000020E610000059CFFF6181385D40536FB2B222E84340	CAMPUS
11559388769	JUNCTION	0101000020E610000052DBE10A83385D40FF4701FD19E84340	CAMPUS
11559397472	JUNCTION	0101000020E6100000D455CBE7A6385D405F9099B0A2E84340	CAMPUS
11559397473	JUNCTION	0101000020E610000086B5E7E8A7385D409B046F48A3E84340	CAMPUS
11821207564	JUNCTION	0101000020E6100000A04BDD3A24375D40BB7D569929E84340	CAMPUS
11821207565	JUNCTION	0101000020E610000035B22B2D23375D409D08878329E84340	CAMPUS
11821207566	JUNCTION	0101000020E6100000B8E9CF7E24375D40102219726CE84340	CAMPUS
11821207567	JUNCTION	0101000020E61000004D501E7123375D406925636B6CE84340	CAMPUS
11821207568	JUNCTION	0101000020E61000001DFA939D23375D407C105DAB98E84340	CAMPUS
11821219795	JUNCTION	0101000020E610000018CDCAF621375D4013865C0421E84340	CAMPUS
11821219796	JUNCTION	0101000020E6100000EF4D1DF521375D40C9F5002725E84340	CAMPUS
11821219797	JUNCTION	0101000020E6100000162C7A4C49375D409CB11EAD20E84340	CAMPUS
11821219798	JUNCTION	0101000020E61000008EB68542DF375D407E24DBAFF1E74340	CAMPUS
11821219799	JUNCTION	0101000020E61000002E94A707E0375D40D08657EDF5E74340	CAMPUS
11821219800	JUNCTION	0101000020E61000003EB2B96A1E385D408DADB195E1E74340	CAMPUS
11821219801	JUNCTION	0101000020E6100000984572431D385D40FB84FDE8E5E74340	CAMPUS
11821219802	JUNCTION	0101000020E6100000EC472F0F3E385D403340587CF9E74340	CAMPUS
11821219803	JUNCTION	0101000020E61000008631337D40385D40B16774ACF7E74340	CAMPUS
11821219804	JUNCTION	0101000020E61000003BA2E7BB80385D4034A37AC619E84340	CAMPUS
11821219805	JUNCTION	0101000020E61000006C2CBC267F385D405F4B7E7A22E84340	CAMPUS
11821219806	JUNCTION	0101000020E61000003EA8305BD7385D40FBE769C020E84340	CAMPUS
11821219807	JUNCTION	0101000020E61000003EA8305BD7385D40F1796A9A1CE84340	CAMPUS
11821226069	JUNCTION	0101000020E610000052F3B0AB24375D404D8CC0B398E84340	CAMPUS
11849776565	JUNCTION	0101000020E6100000F00280BE08385D408B7D13549EE54340	CAMPUS
11849776566	JUNCTION	0101000020E61000001AE725B506385D408C69A67B9DE54340	CAMPUS
11849776567	JUNCTION	0101000020E61000002F70D4650C385D403FF1AD5978E54340	CAMPUS
11849776568	JUNCTION	0101000020E6100000B7C0D4850E385D40CED9A78878E54340	CAMPUS
11866848639	JUNCTION	0101000020E6100000D692E92B232C5D408F5CED17A2ED4340	HUAZHUANG
11985443860	JUNCTION	0101000020E61000009249FC40A8385D4045AF50B527E84340	CAMPUS
11985443861	JUNCTION	0101000020E6100000BE4AE3BCA4385D409EE0ACD227E84340	CAMPUS
11985443874	JUNCTION	0101000020E6100000168733BF1A385D403A22DFA5D4E74340	CAMPUS
11985443913	JUNCTION	0101000020E6100000B66455849B375D40B134F0A31AE84340	CAMPUS
11985528103	JUNCTION	0101000020E61000001E9ECA0E16385D40C82EAC76A8E74340	CAMPUS
11987164303	JUNCTION	0101000020E6100000427CBB80722C5D406A12BC218DED4340	HUAZHUANG
11987164305	JUNCTION	0101000020E610000076DC9502772C5D40D45F54F76DED4340	HUAZHUANG
\.


--
-- Data for Name: pilot_zone; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.pilot_zone (code, name, geom) FROM stdin;
CAMPUS	校园片区	0103000020E6100000010000000500000034A2B437F8365D40764F1E166AE54340FED478E926395D40764F1E166AE54340FED478E926395D409B559FABADE8434034A2B437F8365D409B559FABADE8434034A2B437F8365D40764F1E166AE54340
HUAZHUANG	花庄站片区	0103000020E6100000010000002100000051A1BAB9782C5D403315E29178ED4340FF4C73E1762C5D4025BD5E5095ED43409C267D6B712C5D40BDF1FFF4B0ED434095B31C8D682C5D4075BB4D6ECAED43402A28FB9D5C2C5D400A174DC2E0ED4340F6E91D134E2C5D402AF23515F3ED434099918B7B3D2C5D40D666ADB200EE4340A8AD6C7A2B2C5D409C77521509EE434064E597C1182C5D40EE0D19EA0BEE4340211DC308062C5D409C77521509EE43403039A407F42B5D40D666ADB200EE4340D3E01170E32B5D402AF23515F3ED43409FA234E5D42B5D400A174DC2E0ED4340341713F6C82B5D4075BB4D6ECAED43402DA4B217C02B5D40BDF1FFF4B0ED4340CA7DBCA1BA2B5D4025BD5E5095ED4340782975C9B82B5D403315E29178ED4340CA7DBCA1BA2B5D40426D65D35BED43402DA4B217C02B5D40AA38C42E40ED4340341713F6C82B5D40F26E76B526ED43409FA234E5D42B5D405D13776110ED4340D3E01170E32B5D403D388E0EFEEC43403039A407F42B5D4091C31671F0EC4340211DC308062C5D40CBB2710EE8EC434064E597C1182C5D40791CAB39E5EC4340A8AD6C7A2B2C5D40CBB2710EE8EC434099918B7B3D2C5D4091C31671F0EC4340F6E91D134E2C5D403D388E0EFEEC43402A28FB9D5C2C5D405D13776110ED434095B31C8D682C5D40F26E76B526ED43409C267D6B712C5D40AA38C42E40ED4340FF4C73E1762C5D40426D65D35BED434051A1BAB9782C5D403315E29178ED4340
\.


--
-- Data for Name: report_media; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.report_media (id, report_id, object_key_raw, object_key_public, phash, width, height, created_at) FROM stdin;
\.


--
-- Data for Name: review_task; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.review_task (id, target_type, report_id, event_id, reasons, status, assignee, decision, decided_type, decided_severity, decided_by, decided_at, note, created_at) FROM stdin;
\.


--
-- Data for Name: route_detour; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.route_detour (id, event_id, profile, created_at) FROM stdin;
\.


--
-- Data for Name: spatial_ref_sys; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.spatial_ref_sys (srid, auth_name, auth_srid, srtext, proj4text) FROM stdin;
\.


--
-- Data for Name: sys_org; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.sys_org (id, name, org_type, service_area, created_at) FROM stdin;
\.


--
-- Data for Name: sys_user; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.sys_user (id, username, password_hash, display_name, role, org_id, wx_openid, status, created_at, last_login_at) FROM stdin;
\.


--
-- Data for Name: user_consent; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.user_consent (user_id, scope, policy_version, granted_at, revoked_at) FROM stdin;
\.


--
-- Data for Name: user_reputation; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.user_reputation (user_id, alpha, beta, updated_at) FROM stdin;
\.


--
-- Data for Name: volunteer; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.volunteer (user_id, status, skills, intro, org_id, applied_at, reviewed_at, reviewed_by, review_comment, verified_at, version) FROM stdin;
\.


--
-- Data for Name: work_order; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.work_order (id, event_id, org_id, status, severity, sla_deadline, dispatched_at, closed_at, created_at, version) FROM stdin;
\.


--
-- Data for Name: work_order_log; Type: TABLE DATA; Schema: public; Owner: -
--

COPY public.work_order_log (id, order_id, action, from_status, to_status, operator_id, org_id, comment, photo_key, created_at) FROM stdin;
\.


--
-- Name: audit_log_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.audit_log_id_seq', 1, false);


--
-- Name: help_request_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.help_request_id_seq', 1, false);


--
-- Name: metro_entrance_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.metro_entrance_id_seq', 4, true);


--
-- Name: obstacle_event_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.obstacle_event_id_seq', 1, false);


--
-- Name: obstacle_event_status_log_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.obstacle_event_status_log_id_seq', 1, false);


--
-- Name: obstacle_evidence_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.obstacle_evidence_id_seq', 1, false);


--
-- Name: obstacle_report_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.obstacle_report_id_seq', 1, false);


--
-- Name: ped_edge_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.ped_edge_id_seq', 1, false);


--
-- Name: ped_node_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.ped_node_id_seq', 1, false);


--
-- Name: report_media_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.report_media_id_seq', 1, false);


--
-- Name: review_task_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.review_task_id_seq', 1, false);


--
-- Name: route_detour_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.route_detour_id_seq', 1, false);


--
-- Name: sys_org_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.sys_org_id_seq', 1, false);


--
-- Name: sys_user_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.sys_user_id_seq', 1, false);


--
-- Name: work_order_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.work_order_id_seq', 1, false);


--
-- Name: work_order_log_id_seq; Type: SEQUENCE SET; Schema: public; Owner: -
--

SELECT pg_catalog.setval('public.work_order_log_id_seq', 1, false);


--
-- Name: audit_log audit_log_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.audit_log
    ADD CONSTRAINT audit_log_pkey PRIMARY KEY (id);


--
-- Name: edge_penalty edge_penalty_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.edge_penalty
    ADD CONSTRAINT edge_penalty_pkey PRIMARY KEY (edge_id, profile);


--
-- Name: flyway_schema_history flyway_schema_history_pk; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.flyway_schema_history
    ADD CONSTRAINT flyway_schema_history_pk PRIMARY KEY (installed_rank);


--
-- Name: help_request help_request_idempotency_key_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.help_request
    ADD CONSTRAINT help_request_idempotency_key_key UNIQUE (idempotency_key);


--
-- Name: help_request help_request_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.help_request
    ADD CONSTRAINT help_request_pkey PRIMARY KEY (id);


--
-- Name: metro_entrance metro_entrance_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.metro_entrance
    ADD CONSTRAINT metro_entrance_pkey PRIMARY KEY (id);


--
-- Name: metro_entrance metro_entrance_station_name_entrance_code_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.metro_entrance
    ADD CONSTRAINT metro_entrance_station_name_entrance_code_key UNIQUE (station_name, entrance_code);


--
-- Name: obstacle_event obstacle_event_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_event
    ADD CONSTRAINT obstacle_event_pkey PRIMARY KEY (id);


--
-- Name: obstacle_event_status_log obstacle_event_status_log_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_event_status_log
    ADD CONSTRAINT obstacle_event_status_log_pkey PRIMARY KEY (id);


--
-- Name: obstacle_evidence obstacle_evidence_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_evidence
    ADD CONSTRAINT obstacle_evidence_pkey PRIMARY KEY (id);


--
-- Name: obstacle_report obstacle_report_idempotency_key_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_report
    ADD CONSTRAINT obstacle_report_idempotency_key_key UNIQUE (idempotency_key);


--
-- Name: obstacle_report obstacle_report_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_report
    ADD CONSTRAINT obstacle_report_pkey PRIMARY KEY (id);


--
-- Name: obstacle_type obstacle_type_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_type
    ADD CONSTRAINT obstacle_type_pkey PRIMARY KEY (code);


--
-- Name: ped_edge ped_edge_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ped_edge
    ADD CONSTRAINT ped_edge_pkey PRIMARY KEY (id);


--
-- Name: ped_node ped_node_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ped_node
    ADD CONSTRAINT ped_node_pkey PRIMARY KEY (id);


--
-- Name: pilot_zone pilot_zone_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.pilot_zone
    ADD CONSTRAINT pilot_zone_pkey PRIMARY KEY (code);


--
-- Name: report_media report_media_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.report_media
    ADD CONSTRAINT report_media_pkey PRIMARY KEY (id);


--
-- Name: review_task review_task_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.review_task
    ADD CONSTRAINT review_task_pkey PRIMARY KEY (id);


--
-- Name: route_detour route_detour_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.route_detour
    ADD CONSTRAINT route_detour_pkey PRIMARY KEY (id);


--
-- Name: sys_org sys_org_name_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.sys_org
    ADD CONSTRAINT sys_org_name_key UNIQUE (name);


--
-- Name: sys_org sys_org_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.sys_org
    ADD CONSTRAINT sys_org_pkey PRIMARY KEY (id);


--
-- Name: sys_user sys_user_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.sys_user
    ADD CONSTRAINT sys_user_pkey PRIMARY KEY (id);


--
-- Name: sys_user sys_user_username_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.sys_user
    ADD CONSTRAINT sys_user_username_key UNIQUE (username);


--
-- Name: sys_user sys_user_wx_openid_key; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.sys_user
    ADD CONSTRAINT sys_user_wx_openid_key UNIQUE (wx_openid);


--
-- Name: user_consent user_consent_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_consent
    ADD CONSTRAINT user_consent_pkey PRIMARY KEY (user_id, scope);


--
-- Name: user_reputation user_reputation_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_reputation
    ADD CONSTRAINT user_reputation_pkey PRIMARY KEY (user_id);


--
-- Name: volunteer volunteer_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.volunteer
    ADD CONSTRAINT volunteer_pkey PRIMARY KEY (user_id);


--
-- Name: work_order_log work_order_log_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.work_order_log
    ADD CONSTRAINT work_order_log_pkey PRIMARY KEY (id);


--
-- Name: work_order work_order_pkey; Type: CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.work_order
    ADD CONSTRAINT work_order_pkey PRIMARY KEY (id);


--
-- Name: flyway_schema_history_s_idx; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX flyway_schema_history_s_idx ON public.flyway_schema_history USING btree (success);


--
-- Name: idx_audit_target; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_audit_target ON public.audit_log USING btree (target_type, target_id);


--
-- Name: idx_event_first_seen; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_event_first_seen ON public.obstacle_event USING brin (first_seen_at);


--
-- Name: idx_event_live_edge; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_event_live_edge ON public.obstacle_event USING btree (edge_id) WHERE ((edge_id IS NOT NULL) AND ((status)::text = ANY ((ARRAY['PENDING'::character varying, 'ACTIVE'::character varying])::text[])));


--
-- Name: idx_event_live_geog; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_event_live_geog ON public.obstacle_event USING gist (((geom)::public.geography)) WHERE ((status)::text = ANY ((ARRAY['PENDING'::character varying, 'ACTIVE'::character varying])::text[]));


--
-- Name: idx_event_previous; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_event_previous ON public.obstacle_event USING btree (previous_event_id) WHERE (previous_event_id IS NOT NULL);


--
-- Name: idx_event_status_log; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_event_status_log ON public.obstacle_event_status_log USING btree (event_id, created_at);


--
-- Name: idx_event_transition; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_event_transition ON public.obstacle_event USING btree (next_transition_at) WHERE ((status)::text = ANY ((ARRAY['PENDING'::character varying, 'ACTIVE'::character varying])::text[]));


--
-- Name: idx_evidence_event; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_evidence_event ON public.obstacle_evidence USING btree (event_id, created_at);


--
-- Name: idx_help_broadcasting; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_help_broadcasting ON public.help_request USING btree (broadcast_at) WHERE ((status)::text = 'BROADCASTING'::text);


--
-- Name: idx_media_report; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_media_report ON public.report_media USING btree (report_id);


--
-- Name: idx_order_closed; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_order_closed ON public.work_order USING btree (closed_at) WHERE ((status)::text = 'CLOSED'::text);


--
-- Name: idx_order_log; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_order_log ON public.work_order_log USING btree (order_id, created_at);


--
-- Name: idx_order_org_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_order_org_status ON public.work_order USING btree (org_id, status);


--
-- Name: idx_org_area; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_org_area ON public.sys_org USING gist (service_area);


--
-- Name: idx_ped_edge_geom; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_ped_edge_geom ON public.ped_edge USING gist (geom);


--
-- Name: idx_ped_edge_zone; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_ped_edge_zone ON public.ped_edge USING btree (zone) WHERE (zone IS NOT NULL);


--
-- Name: idx_ped_node_geom; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_ped_node_geom ON public.ped_node USING gist (geom);


--
-- Name: idx_ped_node_zone; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_ped_node_zone ON public.ped_node USING btree (zone) WHERE (zone IS NOT NULL);


--
-- Name: idx_report_ai_pending; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_report_ai_pending ON public.obstacle_report USING btree (created_at) WHERE ((status)::text = 'AI_PENDING'::text);


--
-- Name: idx_report_created; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_report_created ON public.obstacle_report USING brin (created_at);


--
-- Name: idx_report_geom; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_report_geom ON public.obstacle_report USING gist (geom);


--
-- Name: idx_review_open; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_review_open ON public.review_task USING btree (created_at) WHERE ((status)::text = 'OPEN'::text);


--
-- Name: idx_route_detour_event; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_route_detour_event ON public.route_detour USING btree (event_id, created_at);


--
-- Name: idx_volunteer_status; Type: INDEX; Schema: public; Owner: -
--

CREATE INDEX idx_volunteer_status ON public.volunteer USING btree (status, applied_at);


--
-- Name: uq_help_open_requester; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_help_open_requester ON public.help_request USING btree (requester_id) WHERE ((status)::text = ANY ((ARRAY['BROADCASTING'::character varying, 'MATCHED'::character varying, 'IN_SERVICE'::character varying])::text[]));


--
-- Name: uq_help_open_volunteer; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_help_open_volunteer ON public.help_request USING btree (volunteer_id) WHERE ((status)::text = ANY ((ARRAY['MATCHED'::character varying, 'IN_SERVICE'::character varying])::text[]));


--
-- Name: uq_order_open_event; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_order_open_event ON public.work_order USING btree (event_id) WHERE ((status)::text <> ALL ((ARRAY['CLOSED'::character varying, 'CANCELLED'::character varying])::text[]));


--
-- Name: uq_review_open_event; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_review_open_event ON public.review_task USING btree (event_id) WHERE (((status)::text = 'OPEN'::text) AND (event_id IS NOT NULL));


--
-- Name: uq_review_open_report; Type: INDEX; Schema: public; Owner: -
--

CREATE UNIQUE INDEX uq_review_open_report ON public.review_task USING btree (report_id) WHERE ((status)::text = 'OPEN'::text);


--
-- Name: edge_penalty edge_penalty_edge_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.edge_penalty
    ADD CONSTRAINT edge_penalty_edge_id_fkey FOREIGN KEY (edge_id) REFERENCES public.ped_edge(id);


--
-- Name: obstacle_evidence fk_evidence_user; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_evidence
    ADD CONSTRAINT fk_evidence_user FOREIGN KEY (user_id) REFERENCES public.sys_user(id);


--
-- Name: obstacle_report fk_report_user; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_report
    ADD CONSTRAINT fk_report_user FOREIGN KEY (user_id) REFERENCES public.sys_user(id);


--
-- Name: user_reputation fk_reputation_user; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_reputation
    ADD CONSTRAINT fk_reputation_user FOREIGN KEY (user_id) REFERENCES public.sys_user(id);


--
-- Name: help_request help_request_requester_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.help_request
    ADD CONSTRAINT help_request_requester_id_fkey FOREIGN KEY (requester_id) REFERENCES public.sys_user(id);


--
-- Name: help_request help_request_volunteer_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.help_request
    ADD CONSTRAINT help_request_volunteer_id_fkey FOREIGN KEY (volunteer_id) REFERENCES public.sys_user(id);


--
-- Name: metro_entrance metro_entrance_node_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.metro_entrance
    ADD CONSTRAINT metro_entrance_node_id_fkey FOREIGN KEY (node_id) REFERENCES public.ped_node(id);


--
-- Name: obstacle_event obstacle_event_edge_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_event
    ADD CONSTRAINT obstacle_event_edge_id_fkey FOREIGN KEY (edge_id) REFERENCES public.ped_edge(id);


--
-- Name: obstacle_event obstacle_event_previous_event_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_event
    ADD CONSTRAINT obstacle_event_previous_event_id_fkey FOREIGN KEY (previous_event_id) REFERENCES public.obstacle_event(id);


--
-- Name: obstacle_event_status_log obstacle_event_status_log_event_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_event_status_log
    ADD CONSTRAINT obstacle_event_status_log_event_id_fkey FOREIGN KEY (event_id) REFERENCES public.obstacle_event(id);


--
-- Name: obstacle_event obstacle_event_type_code_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_event
    ADD CONSTRAINT obstacle_event_type_code_fkey FOREIGN KEY (type_code) REFERENCES public.obstacle_type(code);


--
-- Name: obstacle_evidence obstacle_evidence_event_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_evidence
    ADD CONSTRAINT obstacle_evidence_event_id_fkey FOREIGN KEY (event_id) REFERENCES public.obstacle_event(id);


--
-- Name: obstacle_report obstacle_report_event_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_report
    ADD CONSTRAINT obstacle_report_event_id_fkey FOREIGN KEY (event_id) REFERENCES public.obstacle_event(id);


--
-- Name: obstacle_report obstacle_report_user_type_code_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.obstacle_report
    ADD CONSTRAINT obstacle_report_user_type_code_fkey FOREIGN KEY (user_type_code) REFERENCES public.obstacle_type(code);


--
-- Name: ped_edge ped_edge_zone_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ped_edge
    ADD CONSTRAINT ped_edge_zone_fkey FOREIGN KEY (zone) REFERENCES public.pilot_zone(code);


--
-- Name: ped_node ped_node_zone_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.ped_node
    ADD CONSTRAINT ped_node_zone_fkey FOREIGN KEY (zone) REFERENCES public.pilot_zone(code);


--
-- Name: report_media report_media_report_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.report_media
    ADD CONSTRAINT report_media_report_id_fkey FOREIGN KEY (report_id) REFERENCES public.obstacle_report(id);


--
-- Name: review_task review_task_decided_type_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.review_task
    ADD CONSTRAINT review_task_decided_type_fkey FOREIGN KEY (decided_type) REFERENCES public.obstacle_type(code);


--
-- Name: review_task review_task_event_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.review_task
    ADD CONSTRAINT review_task_event_id_fkey FOREIGN KEY (event_id) REFERENCES public.obstacle_event(id);


--
-- Name: review_task review_task_report_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.review_task
    ADD CONSTRAINT review_task_report_id_fkey FOREIGN KEY (report_id) REFERENCES public.obstacle_report(id);


--
-- Name: route_detour route_detour_event_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.route_detour
    ADD CONSTRAINT route_detour_event_id_fkey FOREIGN KEY (event_id) REFERENCES public.obstacle_event(id);


--
-- Name: sys_user sys_user_org_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.sys_user
    ADD CONSTRAINT sys_user_org_id_fkey FOREIGN KEY (org_id) REFERENCES public.sys_org(id);


--
-- Name: user_consent user_consent_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.user_consent
    ADD CONSTRAINT user_consent_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.sys_user(id);


--
-- Name: volunteer volunteer_org_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.volunteer
    ADD CONSTRAINT volunteer_org_id_fkey FOREIGN KEY (org_id) REFERENCES public.sys_org(id);


--
-- Name: volunteer volunteer_reviewed_by_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.volunteer
    ADD CONSTRAINT volunteer_reviewed_by_fkey FOREIGN KEY (reviewed_by) REFERENCES public.sys_user(id);


--
-- Name: volunteer volunteer_user_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.volunteer
    ADD CONSTRAINT volunteer_user_id_fkey FOREIGN KEY (user_id) REFERENCES public.sys_user(id);


--
-- Name: work_order work_order_event_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.work_order
    ADD CONSTRAINT work_order_event_id_fkey FOREIGN KEY (event_id) REFERENCES public.obstacle_event(id);


--
-- Name: work_order_log work_order_log_operator_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.work_order_log
    ADD CONSTRAINT work_order_log_operator_id_fkey FOREIGN KEY (operator_id) REFERENCES public.sys_user(id);


--
-- Name: work_order_log work_order_log_order_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.work_order_log
    ADD CONSTRAINT work_order_log_order_id_fkey FOREIGN KEY (order_id) REFERENCES public.work_order(id);


--
-- Name: work_order_log work_order_log_org_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.work_order_log
    ADD CONSTRAINT work_order_log_org_id_fkey FOREIGN KEY (org_id) REFERENCES public.sys_org(id);


--
-- Name: work_order work_order_org_id_fkey; Type: FK CONSTRAINT; Schema: public; Owner: -
--

ALTER TABLE ONLY public.work_order
    ADD CONSTRAINT work_order_org_id_fkey FOREIGN KEY (org_id) REFERENCES public.sys_org(id);


--
-- PostgreSQL database dump complete
--

